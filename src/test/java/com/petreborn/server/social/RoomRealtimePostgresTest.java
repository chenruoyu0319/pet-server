package com.petreborn.server.social;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petreborn.server.PetServerApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "PET_DB_URL", matches = ".+")
class RoomRealtimePostgresTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    @Test
    void friendsShareCareAndRecoverChatAfterReconnect() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String origin = "http://127.0.0.1:" + app.getWebServer().getPort();
            String api = origin + "/api/v1";
            Account host = register(api);
            Account visitor = register(api);
            assertEquals(404, get(api + "/rooms/" + host.userId(), visitor).statusCode());
            String guestbook = api + "/rooms/" + host.userId() + "/guestbook";
            assertEquals(401, get(guestbook, null).statusCode());
            assertEquals(404, get(guestbook, visitor).statusCode());
            String giftUrl = api + "/gifts";
            String gift = giftRequest(visitor, "food_basic");
            assertEquals(403, post(giftUrl, host, gift).statusCode());

            String visitorRoomId = "ws" + origin.substring(4) + "/api/v1/live?roomId=" + visitor.userId();
            try (var firstTab = new RoomPeer(visitorRoomId, visitor); var secondTab = new RoomPeer(visitorRoomId, visitor)) {
                var requested = post(api + "/friends/requests", host,
                    json.createObjectNode().put("username", visitor.username()).toString());
                assertEquals(200, requested.statusCode(), requested.body());
                assertTrue(firstTab.take("friends.changed").path("payload").isEmpty());
                assertTrue(secondTab.take("friends.changed").path("payload").isEmpty());
                var accepted = post(api + "/friends/requests/" + host.userId() + "/accept", visitor, null);
                assertEquals(200, accepted.statusCode(), accepted.body());
                assertTrue(secondTab.take("friends.changed").path("payload").isEmpty());
            }
            assertGuestbook(guestbook, host, visitor);
            assertGifts(giftUrl, host, visitor, gift, app.getBean(JdbcClient.class));

            String live = "ws" + origin.substring(4) + "/api/v1/live?roomId=" + host.userId();
            try (var hostRoom = new RoomPeer(live, host); var visitorRoom = new RoomPeer(live, visitor)) {
                assertTrue(visitorRoom.take("room.snapshot").get("payload").get("members").size() >= 1);
                String visits = api + "/rooms/" + host.userId() + "/visits";
                assertEquals(403, get(visits, visitor).statusCode());
                var recent = successful(get(visits, host));
                assertEquals(1, recent.size());
                assertEquals(visitor.userId(), recent.at("/0/roomId").asText());
                visitorRoom.send(json.createObjectNode().put("type", "chat.send").put("content", "你好，小屋").toString());
                var chat = hostRoom.take("chat.message_created").get("payload");
                assertEquals(visitor.userId(), chat.get("senderId").asText());
                assertEquals("你好，小屋", chat.get("content").asText());

                String feed = json.createObjectNode().put("requestId", UUID.randomUUID().toString()).toString();
                var fed = post(api + "/pets/" + visitor.petId() + "/feed", visitor, feed);
                assertEquals(200, fed.statusCode(), fed.body());
                var action = hostRoom.take("room.pet_action").get("payload");
                assertEquals("feed", action.get("action").asText());
                assertEquals(visitor.petId(), action.get("petId").asText());

                visitorRoom.close();
                try (var reconnect = new RoomPeer(live, visitor)) {
                    var snapshot = reconnect.take("room.snapshot").get("payload");
                    assertEquals(2, snapshot.get("members").size());
                    assertEquals(chat.get("id"), snapshot.get("messages").get(0).get("id"));
                    assertEquals(recent, successful(get(visits, host)));
                }
            }
            verifyRoomSettings(api, live, host, visitor);
            assertTeamCare(api, host, visitor, register(api));
            verifyOuting(api, host, register(api), app.getBean(JdbcClient.class));
        }
    }

    private void verifyOuting(String api, Account owner, Account friend, JdbcClient jdbc) throws Exception {
        String goals = api + "/team-care";
        assertEquals(200, post(api + "/friends/requests", owner,
            json.createObjectNode().put("username", friend.username()).toString()).statusCode());
        assertEquals(200, post(api + "/friends/requests/" + owner.userId() + "/accept", friend, null).statusCode());

        UUID expired = UUID.randomUUID();
        var invitation = json.createObjectNode().put("friendId", friend.userId()).put("kind", "outing");
        var first = successful(post(goals, owner, invitation.put("requestId", expired.toString()).toString()));
        assertEquals("outing", first.path("kind").asText());
        jdbc.sql("""
            UPDATE team_care_goals SET created_at=now()-interval '49 hours', expires_at=now()-interval '1 hour',
                invite_day=invite_day-2 WHERE id=?
            """).param(expired).update();
        assertEquals("expired", successful(get(goals, friend)).get(0).path("status").asText());
        assertTrue(successful(get(goals + "/invitations", friend)).isEmpty());
        assertEquals("TEAM_GOAL_EXPIRED", json.readTree(put(goals + "/" + expired + "/answer", friend, "{\"accept\":true}").body()).path("code").asText());

        UUID id = UUID.randomUUID();
        String path = goals + "/" + id;
        var invited = successful(post(goals, owner, invitation.put("requestId", id.toString()).toString()));
        assertEquals(json.readTree("[\"study\",\"travel\"]"), invited.path("actions"));
        assertEquals(409, post(goals, owner, invitation.deepCopy().put("kind", "care").toString()).statusCode());
        var accepted = successful(put(path + "/answer", friend, "{\"accept\":true}"));
        assertEquals("active", accepted.path("status").asText());
        assertEquals(409, post(path + "/claim", owner, null).statusCode());
        for (Account participant : java.util.List.of(owner, friend)) {
            for (String kind : java.util.List.of("study", "travel")) {
                UUID run = UUID.randomUUID();
                var activity = json.createObjectNode().put("kind", kind).put("requestId", run.toString());
                assertEquals(200, post(api + "/activities", participant, activity.toString()).statusCode());
                jdbc.sql("UPDATE work_runs SET started_at=now()-interval '13 minutes', finishes_at=now()-interval '1 minute' WHERE id=?")
                    .param(run).update();
                assertEquals(200, post(api + "/activities/" + run + "/claim", participant, null).statusCode());
            }
        }
        assertTrue(successful(get(goals, owner)).get(0).path("canClaim").asBoolean());
        assertTrue(successful(post(path + "/claim", owner, null)).at("/mine/claimed").asBoolean());
        assertEquals("completed", successful(post(path + "/claim", friend, null)).path("status").asText());
        assertEquals("completed", successful(post(path + "/claim", friend, null)).path("status").asText());
        assertEquals(1L, jdbc.sql("SELECT count(*) FROM wallet_entries WHERE user_id=? AND kind='team_care_reward' AND source_id=?")
            .params(UUID.fromString(friend.userId()), id.toString()).query(Long.class).single());
    }

    private void verifyRoomSettings(String api, String live, Account host, Account visitor) throws Exception {
        String room = api + "/rooms/" + host.userId();
        String url = room + "/settings";
        String variation = """
            {"backdrop":"garden","lighting":"moonlight","visitsOpen":true,"revision":0}
            """;
        assertEquals("warm", successful(get(room, host)).at("/settings/backdrop").asText());
        assertEquals(403, put(url, visitor, variation).statusCode());
        assertEquals(400, put(url, host, variation.replace("garden", "invalid")).statusCode());
        try (var owner = new RoomPeer(live, host); var guest = new RoomPeer(live, visitor)) {
            guest.take("room.snapshot");
            var appearance = successful(put(url, host, variation));
            assertEquals(1, appearance.path("revision").asInt());
            assertEquals(appearance, guest.take("room.settings_changed").path("payload"));
            assertEquals(appearance, owner.take("room.settings_changed").path("payload"));
            assertEquals(appearance, successful(put(url, host, variation)));
            assertEquals(409, put(url, host, variation.replace("garden", "warm")).statusCode());

            String closed = variation.replace("true", "false").replace("\"revision\":0", "\"revision\":1");
            var privateRoom = successful(put(url, host, closed));
            assertEquals(privateRoom, owner.take("room.settings_changed").path("payload"));
            assertEquals(4003, guest.closed.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
            assertEquals(404, get(room, visitor).statusCode());
            assertEquals(404, get(room + "/furniture", visitor).statusCode());
            assertEquals(404, get(room + "/guestbook", visitor).statusCode());
            assertEquals(404, post(room + "/guestbook", visitor,
                json.createObjectNode().put("requestId", UUID.randomUUID().toString()).put("content", "测试").toString()).statusCode());
            assertTrue(successful(get(api + "/friends", visitor)).at("/0/roomId").isNull());
            var rejected = http.newWebSocketBuilder().header("Cookie", visitor.cookie())
                .buildAsync(URI.create(live), new WebSocket.Listener() {})
                .handle((socket, failure) -> failure).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertNotNull(rejected);

            String reopened = variation.replace("\"revision\":0", "\"revision\":2");
            var publicRoom = successful(put(url, host, reopened));
            assertEquals(publicRoom, owner.take("room.settings_changed").path("payload"));
            assertEquals(host.userId(), successful(get(api + "/friends", visitor)).at("/0/roomId").asText());
            try (var rejoined = new RoomPeer(live, visitor)) {
                assertEquals(publicRoom, rejoined.take("room.snapshot").at("/payload/room/settings"));
            }
        }
    }

    private void assertTeamCare(String api, Account host, Account visitor, Account stranger) throws Exception {
        String url = api + "/team-care";
        String invitations = url + "/invitations";
        String id = UUID.randomUUID().toString();
        var invite = json.createObjectNode().put("requestId", id).put("friendId", visitor.userId()).toString();
        assertEquals(403, post(url, stranger, invite).statusCode());
        var invited = successful(post(url, host, invite));
        assertEquals("pending", invited.path("status").asText());
        assertEquals(401, get(invitations, null).statusCode());
        assertTrue(successful(get(invitations, host)).isEmpty());
        assertTrue(successful(get(invitations, stranger)).isEmpty());
        assertEquals(id, successful(get(invitations, visitor)).at("/0/id").asText());
        assertEquals(invited, successful(post(url, host, invite)));
        String goal = url + "/" + id;
        assertEquals(403, put(goal + "/answer", host, "{\"accept\":true}").statusCode());
        assertEquals(404, put(goal + "/answer", stranger, "{\"accept\":true}").statusCode());
        var accepted = successful(put(goal + "/answer", visitor, "{\"accept\":true}"));
        assertEquals("active", accepted.path("status").asText());
        assertTrue(successful(get(invitations, visitor)).isEmpty());
        assertEquals(0, accepted.at("/mine/completed").size());
        assertEquals(409, post(goal + "/claim", host, null).statusCode());

        for (var actor : java.util.List.of(host, visitor)) {
            for (String action : java.util.List.of("feed", "play", "clean")) {
                var data = json.createObjectNode().put("requestId", UUID.randomUUID().toString()).toString();
                assertEquals(200, post(api + "/pets/" + actor.petId() + "/" + action, actor, data).statusCode());
            }
        }
        var progress = successful(get(url, host)).get(0);
        assertEquals(3, progress.at("/mine/completed").size());
        assertEquals(3, progress.at("/friend/completed").size());
        assertTrue(progress.path("canClaim").asBoolean());
        var hostClaim = successful(post(goal + "/claim", host, null));
        assertEquals(hostClaim, successful(post(goal + "/claim", host, null)));
        assertEquals("completed", successful(post(goal + "/claim", visitor, null)).path("status").asText());
        assertEquals(4L, successful(get(api + "/wallet/history", host)).path("balance").asLong());
        assertEquals(4L, successful(get(api + "/wallet/history", visitor)).path("balance").asLong());
    }

    private void assertGifts(String url, Account host, Account visitor, String gift, JdbcClient jdbc) throws Exception {
        assertEquals(401, get(url, null).statusCode());
        assertEquals(400, post(url, host, giftRequest(visitor, "travel_postcard")).statusCode());
        var message = request(url, host).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(gift)).build();
        var first = http.sendAsync(message, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(message, HttpResponse.BodyHandlers.ofString());
        var sent = successful(first.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
        assertEquals(sent, successful(second.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)));
        assertEquals(2, sent.path("remaining").asInt());
        assertEquals(1, sent.path("entries").size());
        var received = successful(get(url, visitor));
        assertEquals(sent.at("/entries/0"), received.at("/entries/0"));
        assertEquals(9, jdbc.sql("SELECT quantity FROM inventories WHERE user_id=? AND item_code='food_basic'")
            .param(UUID.fromString(host.userId())).query(Integer.class).single());
        assertEquals(11, jdbc.sql("SELECT quantity FROM inventories WHERE user_id=? AND item_code='food_basic'")
            .param(UUID.fromString(visitor.userId())).query(Integer.class).single());
        assertEquals("ITEM_UNAVAILABLE", json.readTree(post(url, host, giftRequest(visitor, "food_porridge")).body()).path("code").asText());
        assertEquals(1, successful(post(url, host, giftRequest(visitor, "food_basic"))).path("remaining").asInt());
        assertEquals(0, successful(post(url, host, giftRequest(visitor, "soap_basic"))).path("remaining").asInt());
        assertEquals("GIFT_LIMIT_REACHED", json.readTree(post(url, host, giftRequest(visitor, "soap_basic")).body()).path("code").asText());
        assertEquals(3, successful(post(url, host, gift)).path("entries").size());
    }

    private String giftRequest(Account recipient, String itemCode) {
        return json.createObjectNode().put("recipientId", recipient.userId()).put("itemCode", itemCode)
            .put("requestId", UUID.randomUUID().toString()).toString();
    }

    private void assertGuestbook(String url, Account host, Account visitor) throws Exception {
        UUID requestId = UUID.randomUUID();
        var body = json.createObjectNode().put("requestId", requestId.toString()).put("content", "下次再来串门！");
        var request = request(url, visitor).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var retry = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var entry = successful(first.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS));
        assertEquals(entry, successful(retry.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)));
        assertEquals(visitor.userId(), entry.path("authorId").asText());
        var list = successful(get(url, host));
        assertEquals(1, list.size());
        assertEquals(entry, list.get(0));
        assertEquals(1, successful(get(url + "/unread", host)).path("count").asInt());
        assertEquals(403, get(url + "/unread", visitor).statusCode());
        String readingPosition = json.createObjectNode().put("throughId", entry.path("id").asText()).toString();
        assertEquals(403, put(url + "/read", visitor, readingPosition).statusCode());
        assertEquals(0, successful(put(url + "/read", host, readingPosition)).path("count").asInt());
        var newer = successful(post(url, visitor, json.createObjectNode().put("requestId", UUID.randomUUID().toString())
            .put("content", "新留言").toString()));
        assertEquals(1, successful(put(url + "/read", host, readingPosition)).path("count").asInt());
        assertEquals(1, successful(get(url + "/unread", host)).path("count").asInt());
        assertEquals(204, http.send(request(url + "/" + newer.path("id").asText(), host).DELETE().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(0, successful(get(url + "/unread", host)).path("count").asInt());
        assertEquals(409, post(url, visitor, body.deepCopy().put("content", "不同的留言").toString()).statusCode());

        String entryUrl = url + "/" + entry.path("id").asText();
        assertEquals(403, http.send(request(entryUrl, visitor).DELETE().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(204, http.send(request(entryUrl, host).DELETE().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(204, http.send(request(entryUrl, host).DELETE().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(409, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertTrue(successful(get(url, host)).isEmpty());
        assertTrue(successful(get(url, visitor)).isEmpty());
    }

    @Test
    void ownedFurnitureIsSavedOnceAndSharedWithFriends() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String origin = "http://127.0.0.1:" + app.getWebServer().getPort();
            String api = origin + "/api/v1";
            var host = register(api);
            var visitor = register(api);
            String furniture = api + "/rooms/" + host.userId() + "/furniture";
            String left = layout(0, "left");
            assertEquals(401, get(furniture, null).statusCode());
            assertEquals(404, get(furniture, visitor).statusCode());
            assertEquals(404, put(furniture, visitor, left).statusCode());
            assertEquals(409, put(furniture, host, left).statusCode());

            var workId = UUID.randomUUID();
            assertEquals(200, post(api + "/work", host, json.createObjectNode()
                .put("requestId", workId.toString()).toString()).statusCode());
            var jdbc = app.getBean(JdbcClient.class);
            jdbc.sql("""
                UPDATE work_runs SET started_at=now()-interval '6 minutes', finishes_at=now()-interval '1 minute' WHERE id=?
                """).param(workId).update();
            assertEquals(200, post(api + "/work/" + workId + "/claim", host, null).statusCode());
            String exchange = api + "/shop/exchange";
            String purchase = json.createObjectNode().put("itemCode", "furniture_lamp")
                .put("requestId", UUID.randomUUID().toString()).toString();
            var receipt = successful(post(exchange, host, purchase));
            assertEquals(receipt, successful(post(exchange, host, purchase)));
            assertEquals(1L, receipt.path("balance").asLong());
            assertEquals(1, jdbc.sql("SELECT quantity FROM inventories WHERE user_id=? AND item_code='furniture_lamp'")
                .param(UUID.fromString(host.userId())).query(Integer.class).single());

            assertEquals(200, post(api + "/friends/requests", host,
                json.createObjectNode().put("username", visitor.username()).toString()).statusCode());
            assertEquals(200, post(api + "/friends/requests/" + host.userId() + "/accept", visitor, null).statusCode());
            assertEquals(403, put(furniture, visitor, left).statusCode());
            assertEquals(409, put(furniture, host, layout(0, "left", "middle")).statusCode());
            assertEquals(400, put(furniture, host, layout(0, "left", "left")).statusCode());

            String live = "ws" + origin.substring(4) + "/api/v1/live?roomId=" + host.userId();
            try (var peer = new RoomPeer(live, visitor)) {
                assertEquals(0L, peer.take("room.snapshot").at("/payload/furniture/revision").asLong());
                var saved = successful(put(furniture, host, left));
                assertEquals(1L, saved.path("revision").asLong());
                assertEquals(saved, successful(put(furniture, host, left)));
                assertEquals(saved, peer.take("room.furniture_changed").path("payload"));
                assertEquals(saved, successful(get(furniture, visitor)));
            }

            var moved = successful(put(furniture, host, layout(1, "right")));
            assertEquals(2L, moved.path("revision").asLong());
            assertEquals("right", moved.at("/placements/0/slot").asText());
            assertEquals(409, put(furniture, host, left).statusCode());
            try (var reconnect = new RoomPeer(live, visitor)) {
                assertEquals(moved, reconnect.take("room.snapshot").at("/payload/furniture"));
                var cleared = successful(put(furniture, host, layout(2)));
                assertEquals(3L, cleared.path("revision").asLong());
                assertTrue(cleared.path("placements").isEmpty());
                assertEquals(cleared, reconnect.take("room.furniture_changed").path("payload"));
                jdbc.sql("UPDATE wallets SET balance = balance + 11 WHERE user_id = ?")
                    .param(UUID.fromString(host.userId())).update();
                for (String code : java.util.List.of("furniture_plant", "furniture_radio")) {
                    assertEquals(200, post(exchange, host, json.createObjectNode().put("itemCode", code)
                        .put("requestId", UUID.randomUUID().toString()).toString()).statusCode());
                }
                String batch = """
                    {"revision":3,"placements":[{"slot":"left","itemCode":"furniture_lamp"},
                    {"slot":"far_left","itemCode":"furniture_plant"},{"slot":"far_right","itemCode":"furniture_radio"}]}
                    """;
                var saved = successful(put(furniture, host, batch));
                assertEquals(4, saved.path("revision").asInt());
                assertEquals(3, saved.path("placements").size());
                assertEquals(saved, reconnect.take("room.furniture_changed").path("payload"));
                assertEquals(409, put(furniture, host, layout(3)).statusCode());
                verifyPresets(furniture, host, visitor, reconnect, jdbc);
            }
        }
    }

    private void verifyPresets(String furniture, Account host, Account visitor, RoomPeer peer, JdbcClient jdbc) throws Exception {
        String presets = furniture + "/presets";
        String preset = presets + "/" + UUID.randomUUID();
        var draft = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(layout(4, "right"));
        draft.put("name", "窗边台灯");
        assertEquals(401, get(presets, null).statusCode());
        assertEquals(403, get(presets, visitor).statusCode());
        assertEquals(403, put(preset, visitor, draft.toString()).statusCode());
        var before = successful(get(furniture, visitor));
        var saved = successful(put(preset, host, draft.toString()));
        assertEquals("窗边台灯", saved.path("name").asText());
        assertEquals(saved, successful(get(presets, host)).get(0));
        assertEquals(before, successful(get(furniture, visitor)));
        assertEquals(409, put(presets + "/" + UUID.randomUUID(), host, draft.toString()).statusCode());

        var applied = successful(put(furniture, host, layout(4, "right")));
        assertEquals(5L, applied.path("revision").asLong());
        assertEquals(applied, peer.take("room.furniture_changed").path("payload"));
        assertEquals(saved, successful(put(preset, host, draft.toString())));
        assertEquals(409, put(presets + "/" + UUID.randomUUID(), host, draft.deepCopy().put("name", "旧版本").toString()).statusCode());
        var cleared = successful(put(furniture, host, layout(5)));
        assertEquals(cleared, peer.take("room.furniture_changed").path("payload"));

        jdbc.sql("UPDATE inventories SET quantity = 0 WHERE user_id = ? AND item_code = 'furniture_lamp'")
            .param(UUID.fromString(host.userId())).update();
        var rejected = put(furniture, host, layout(6, "right"));
        assertEquals(409, rejected.statusCode());
        assertEquals("FURNITURE_NOT_OWNED", json.readTree(rejected.body()).path("code").asText());
        assertEquals(cleared, successful(get(furniture, visitor)));

        var remove = request(preset, host).DELETE().build();
        assertEquals(204, http.send(remove, HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(204, http.send(remove, HttpResponse.BodyHandlers.discarding()).statusCode());
        assertTrue(successful(get(presets, host)).isEmpty());
        assertEquals(409, put(preset, host, draft.toString()).statusCode());
    }

    private String layout(long revision, String... slots) {
        var request = json.createObjectNode().put("revision", revision);
        var placements = request.putArray("placements");
        for (String slot : slots) {
            placements.addObject().put("slot", slot).put("itemCode", "furniture_lamp");
        }
        return request.toString();
    }

    private HttpResponse<String> put(String url, Account account, String body) throws Exception {
        return http.send(request(url, account).header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode successful(HttpResponse<String> response) throws Exception {
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    private Account register(String api) throws Exception {
        String username = "rt_" + UUID.randomUUID().toString().substring(0, 10).replace("-", "");
        var body = json.createObjectNode().put("username", username).put("password", UUID.randomUUID().toString());
        var result = post(api + "/auth/register", null, body.toString());
        assertEquals(201, result.statusCode(), result.body());
        var payload = json.readTree(result.body());
        String cookie = result.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        return new Account(payload.get("userId").asText(), payload.get("petId").asText(), username, cookie);
    }

    private HttpResponse<String> get(String url, Account account) throws Exception {
        return http.send(request(url, account).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String url, Account account, String body) throws Exception {
        var request = request(url, account);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return http.send(request.POST(body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String url, Account account) {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT);
        return account == null ? request : request.header("Cookie", account.cookie());
    }

    private record Account(String userId, String petId, String username, String cookie) {
    }

    private final class RoomPeer implements AutoCloseable {
        private final LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final WebSocket socket;
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();

        RoomPeer(String url, Account account) throws Exception {
            socket = http.newWebSocketBuilder().header("Cookie", account.cookie()).connectTimeout(TIMEOUT)
                .buildAsync(URI.create(url), new WebSocket.Listener() {
                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket connection, CharSequence part, boolean last) {
                        buffer.append(part);
                        if (last) {
                            messages.add(buffer.toString());
                            buffer.setLength(0);
                        }
                        connection.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket connection, int status, String reason) {
                        closed.complete(status);
                        return null;
                    }
                }).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        }

        JsonNode take(String type) throws Exception {
            long stop = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < stop) {
                String raw = messages.poll(Math.max(1, stop - System.nanoTime()), TimeUnit.NANOSECONDS);
                assertNotNull(raw, "Missing event " + type);
                var event = json.readTree(raw);
                if (type.equals(event.get("type").asText())) {
                    return event;
                }
            }
            throw new AssertionError("Missing event " + type);
        }

        void send(String text) throws Exception {
            socket.sendText(text, true).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        }

        @Override
        public void close() {
            if (!socket.isOutputClosed()) {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "test finished");
            }
        }
    }
}

