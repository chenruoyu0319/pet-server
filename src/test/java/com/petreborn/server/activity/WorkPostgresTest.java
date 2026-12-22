package com.petreborn.server.activity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petreborn.server.PetServerApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "PET_DB_URL", matches = ".+")
class WorkPostgresTest {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Test
    void unlocksRoutesRewardsCollectionsAndHonorsRotationGrace() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .initializers(context -> context.getBeanFactory().registerSingleton("rotationTestClock",
                    Clock.fixed(Instant.parse("2026-12-07T16:00:00Z"), ZoneOffset.UTC)))
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            var owner = register(api);
            var other = register(api);
            var jdbc = app.getBean(JdbcClient.class);
            var activities = api + "/activities";
            var locked = content(send(request(activities, owner).GET().build()));
            assertEquals(6, locked.path("destinations").size());
            assertFalse(locked.at("/destinations/0/visited").asBoolean());
            var catalog = content(send(request(api + "/collections", owner).GET().build())).path("catalog");
            assertEquals(10, catalog.size());
            assertEquals("前往萤火溪并领取纪念品", catalog.get(5).path("source").asText());
            assertEquals(0, catalog.get(5).path("quantity").asInt());
            assertEquals("DESTINATION_LOCKED", json.readTree(send(start(activities, owner, UUID.randomUUID(), "travel", "lake")).body()).path("code").asText());
            assertEquals("DESTINATION_LOCKED", json.readTree(send(start(activities, owner, UUID.randomUUID(), "travel", "forest")).body()).path("code").asText());
            assertEquals("DESTINATION_LOCKED", json.readTree(send(start(activities, owner, UUID.randomUUID(), "travel", "creek")).body()).path("code").asText());
            assertEquals(409, send(postRequest(api + "/collections/weekend_trip/claim", owner)).statusCode());
            String badges = api + "/rooms/" + owner.id() + "/badges";
            assertEquals(409, send(selectBadge(badges, owner, "weekend_trip")).statusCode());
            assertEquals(404, send(selectBadge(badges, other, "weekend_trip")).statusCode());
            assertDestination(activities, owner, jdbc, "park", "travel_postcard", 12);
            assertDestination(activities, owner, jdbc, "seaside", "travel_shell", 16);
            assertDestination(activities, owner, jdbc, "mountain", "travel_leaf", 20);
            assertDestination(activities, owner, jdbc, "forest", "travel_pinecone", 28);
            assertEquals(409, send(start(activities, owner, UUID.randomUUID(), "travel", "creek")).statusCode());
            jdbc.sql("UPDATE pets SET growth=24 WHERE owner_user_id=?").param(owner.id()).update();
            assertDestination(activities, owner, jdbc, "lake", "travel_reed", 24);
            assertDestination(activities, owner, jdbc, "creek", "travel_firefly_card", 32);
            assertTrue(content(send(request(activities, owner).GET().build())).at("/destinations/5/visited").asBoolean());
            assertFalse(content(send(request(activities, other).GET().build())).at("/destinations/5/visited").asBoolean());
            assertEquals(1, content(send(request(api + "/collections", owner).GET().build())).at("/catalog/5/quantity").asInt());
            String journal = api + "/travel-journal";
            var postcard = content(send(request(journal + "?destination=creek", owner).GET().build())).path("entries").get(0);
            assertEquals("萤火溪来信", postcard.at("/postcard/title").asText());
            var receivedDay = Instant.parse(postcard.path("claimedAt").asText()).atZone(DailyCareService.DAY_ZONE).toLocalDate();
            assertEquals(postcard, content(send(request(journal + "?destination=creek&from=" + receivedDay + "&through="
                + receivedDay, owner).GET().build())).path("entries").get(0));
            assertTrue(content(send(request(journal + "?through=" + receivedDay.minusDays(1), owner).GET().build())).path("entries").isEmpty());
            assertTrue(content(send(request(journal + "?destination=creek", other).GET().build())).path("entries").isEmpty());
            assertEquals(400, send(request(journal + "?from=" + receivedDay + "&through=" + receivedDay.minusDays(1), owner).GET().build()).statusCode());

            var claim = postRequest(api + "/collections/weekend_trip/claim", owner);
            var first = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
            var second = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
            assertEquals(4L, content(first.get()).path("balance").asLong());
            assertEquals(4L, content(second.get()).path("balance").asLong());
            assertEquals(0L, content(send(request(api + "/collections", other).GET().build())).path("balance").asLong());
            var selected = content(send(selectBadge(badges, owner, "weekend_trip")));
            assertEquals(1, selected.path("revision").asLong());
            assertEquals(selected, content(send(selectBadge(badges, owner, "weekend_trip"))));
            assertEquals("weekend_trip", content(send(request(api + "/rooms/" + owner.id(), owner).GET().build())).path("badgeCode").asText());
            assertEquals(2, content(send(selectBadge(badges, owner, null))).path("revision").asLong());

            assertRotation(api, other, jdbc);
        }
    }

    private void assertRotation(String api, Account account, JdbcClient jdbc) throws Exception {
        String badWindow = """
            INSERT INTO activity_rotation_windows VALUES (?, ?, 'travel', 2, 4,
                TIMESTAMPTZ '2040-01-01 00:00Z', TIMESTAMPTZ '2040-01-08 00:00Z', CAST(? AS timestamptz))
            """;
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.sql(badWindow).params("bad code", "测试", "2040-01-10 00:00Z").update());
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.sql(badWindow).params("qa-bad-label", "   ", "2040-01-10 00:00Z").update());
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.sql(badWindow).params("qa-bad-date", "测试", "infinity").update());
        String url = api + "/rotation";
        var expired = postRequest(url + "/cozy-week-3/claim", account);
        assertEquals("ROTATION_CLOSED", json.readTree(send(expired).body()).path("code").asText());
        var view = content(send(request(url, account).GET().build()));
        assertEquals("cozy-week-2", view.at("/entries/0/window/code").asText());
        assertEquals("cozy-week-1", view.at("/entries/1/window/code").asText());
        var claim = postRequest(url + "/cozy-week-1/claim", account);
        for (String time : java.util.List.of("2026-11-29T16:00:00Z", "2026-12-06T16:00:00Z")) {
            insertTravelClaim(account, jdbc, time);
        }
        assertEquals(1, content(send(request(url, account).GET().build())).at("/entries/1/progress").asInt());
        assertEquals("ROTATION_INCOMPLETE", json.readTree(send(claim).body()).path("code").asText());
        insertTravelClaim(account, jdbc, "2026-12-06T15:59:59Z");
        var first = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
        var retry = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
        assertEquals(4L, content(first.get()).path("balance").asLong());
        assertEquals(4L, content(retry.get()).path("balance").asLong());
        for (String timestamp : java.util.List.of("2026-12-06T16:05:00Z", "2026-12-07T15:00:00Z")) {
            var at = Instant.parse(timestamp).atOffset(ZoneOffset.UTC);
            jdbc.sql("""
                INSERT INTO work_runs (id, user_id, started_at, finishes_at, claimed_at, reward, activity_kind, growth_reward)
                VALUES (?, ?, ?, ?, ?, 0, 'study', 4)
                """).params(UUID.randomUUID(), account.id(), at.minusMinutes(9), at.minusMinutes(1), at).update();
        }
        var nextClaim = postRequest(url + "/cozy-week-2/claim", account);
        assertEquals(8L, content(send(nextClaim)).path("balance").asLong());
        assertEquals(8L, content(send(nextClaim)).path("balance").asLong());
        assertEquals(8L, content(send(claim)).path("balance").asLong());
    }

    private void insertTravelClaim(Account account, JdbcClient jdbc, String time) {
        var at = Instant.parse(time).atOffset(ZoneOffset.UTC);
        jdbc.sql("""
            INSERT INTO work_runs (id, user_id, started_at, finishes_at, claimed_at, reward, activity_kind, souvenir_item_code)
            VALUES (?, ?, ?, ?, ?, 0, 'travel', 'travel_postcard')
            """).params(UUID.randomUUID(), account.id(), at.minusMinutes(15), at.minusMinutes(1), at).update();
    }

    private HttpRequest postRequest(String url, Account owner) {
        return request(url, owner).POST(HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest selectBadge(String url, Account owner, String code) {
        var body = json.createObjectNode().put("code", code);
        return request(url, owner).header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body.toString())).build();
    }


    @Test
    void restoresWorkAndCreditsTheWalletOnlyOnce() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            Account owner = register(api);
            Account other = register(api);
            String endpoint = api + "/work";
            assertEquals(401, send(request(endpoint, null).GET().build()).statusCode());
            assertEquals("idle", content(send(request(endpoint, owner).GET().build())).path("status").asText());

            UUID id = UUID.randomUUID();
            var started = content(send(start(endpoint, owner, id)));
            assertEquals("running", started.path("status").asText());
            assertEquals(id.toString(), started.path("run").path("id").asText());
            assertEquals(started.path("run"), content(send(start(endpoint, owner, id))).path("run"));
            assertEquals(started.path("run"), content(send(request(endpoint, owner).GET().build())).path("run"));
            assertEquals(409, send(start(endpoint, owner, UUID.randomUUID())).statusCode());
            assertEquals(404, send(claim(endpoint, other, id)).statusCode());
            assertEquals(409, send(claim(endpoint, owner, id)).statusCode());

            JdbcClient jdbc = app.getBean(JdbcClient.class);
            jdbc.sql("""
                UPDATE work_runs SET started_at=now()-interval '6 minutes', finishes_at=now()-interval '1 minute'
                WHERE id=?
                """).param(id).update();
            assertEquals("ready", content(send(request(endpoint, owner).GET().build())).path("status").asText());

            var first = http.sendAsync(claim(endpoint, owner, id), HttpResponse.BodyHandlers.ofString());
            var second = http.sendAsync(claim(endpoint, owner, id), HttpResponse.BodyHandlers.ofString());
            for (var entry : java.util.List.of(first.get(), second.get())) {
                JsonNode result = content(entry);
                assertEquals("claimed", result.path("status").asText());
                assertEquals(6, result.path("balance").asLong());
            }
            assertEquals(1L, jdbc.sql("SELECT count(*) FROM wallet_entries WHERE user_id=?")
                .param(owner.id()).query(Long.class).single());
            var idle = content(send(request(endpoint, owner).GET().build()));
            assertEquals("idle", idle.path("status").asText());
            assertEquals(6, idle.path("balance").asLong());
            assertEquals("running", content(send(start(endpoint, owner, UUID.randomUUID()))).path("status").asText());
        }
    }

    @Test
    void restoresStudyAndTravelAndGrantsTheirRewardsOnlyOnce() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            String endpoint = api + "/activities";
            var owner = register(api);
            var other = register(api);
            var jdbc = app.getBean(JdbcClient.class);
            var study = UUID.randomUUID();
            var travel = UUID.randomUUID();

            assertEquals(401, send(request(endpoint, null).GET().build()).statusCode());
            assertEquals("INVALID_ACTIVITY_KIND", json.readTree(send(start(endpoint, owner, study, "sleep")).body())
                .path("code").asText());
            var started = content(send(start(endpoint, owner, study, "study")));
            assertEquals("study", started.at("/run/kind").asText());
            assertEquals(4, started.at("/run/growthReward").asInt());
            assertEquals(started.path("run"), content(send(start(endpoint, owner, study, "study"))).path("run"));
            assertEquals(started.path("run"), content(send(request(endpoint, owner).GET().build())).path("run"));
            assertEquals("REQUEST_ID_REUSED", json.readTree(send(start(endpoint, owner, study, "travel")).body())
                .path("code").asText());
            assertEquals(409, send(start(api + "/work", owner, UUID.randomUUID())).statusCode());
            assertEquals(409, send(start(endpoint, owner, travel, "travel")).statusCode());
            assertEquals(409, send(claim(endpoint, owner, study)).statusCode());
            assertEquals(404, send(claim(endpoint, other, study)).statusCode());
            assertEquals(404, send(claim(api + "/work", owner, study)).statusCode());

            finish(jdbc, study);
            assertEquals("ready", content(send(request(endpoint, owner).GET().build())).path("status").asText());
            assertEquals(409, send(start(endpoint, owner, travel, "travel")).statusCode());
            assertConcurrentClaims(endpoint, owner, study);
            assertEquals(4L, jdbc.sql("SELECT growth FROM pets WHERE owner_user_id=?")
                .param(owner.id()).query(Long.class).single());

            var travelStarted = content(send(start(endpoint, owner, travel, "travel")));
            assertEquals("travel_postcard", travelStarted.at("/run/souvenirItemCode").asText());
            assertEquals(409, send(start(endpoint, owner, UUID.randomUUID(), "work")).statusCode());
            finish(jdbc, travel);
            assertEquals("ready", content(send(request(endpoint, owner).GET().build())).path("status").asText());
            assertConcurrentClaims(endpoint, owner, travel);
            var inventory = content(send(request(api + "/inventory", owner).GET().build()));
            assertEquals(1, jdbc.sql("SELECT quantity FROM inventories WHERE user_id=? AND item_code='travel_postcard'")
                .param(owner.id()).query(Integer.class).single());
            assertTrue(inventory.findValuesAsText("itemCode").contains("travel_postcard"));
            assertDestination(endpoint, owner, jdbc, "seaside", "travel_shell", 16);
            assertDestination(endpoint, owner, jdbc, "mountain", "travel_leaf", 20);
            assertMilestones(api, owner, other, jdbc);
            assertTravelJournal(api, owner, other, jdbc);
            assertRest(endpoint, owner, other, jdbc);
            assertEquals("idle", content(send(request(endpoint, owner).GET().build())).path("status").asText());
            assertEquals("running", content(send(start(api + "/work", owner, UUID.randomUUID()))).path("status").asText());
            assertEquals("work", content(send(request(endpoint, owner).GET().build())).at("/run/kind").asText());
        }
    }

    private void assertRest(String endpoint, Account owner, Account other, JdbcClient jdbc) throws Exception {
        UUID id = UUID.randomUUID();
        var run = content(send(start(endpoint, owner, id, "rest"))).path("run");
        assertEquals("rest", run.path("kind").asText());
        assertEquals(5, Duration.between(java.time.Instant.parse(run.path("startedAt").asText()),
            java.time.Instant.parse(run.path("finishesAt").asText())).toMinutes());
        assertEquals(run, content(send(start(endpoint, owner, id, "rest"))).path("run"));
        assertEquals(409, send(start(endpoint, owner, UUID.randomUUID(), "study")).statusCode());
        assertEquals(404, send(claim(endpoint, other, id)).statusCode());
        assertEquals(409, send(claim(endpoint, owner, id)).statusCode());
        finish(jdbc, id);
        assertEquals("ready", content(send(request(endpoint, owner).GET().build())).path("status").asText());
        var received = content(send(claim(endpoint, owner, id)));
        assertEquals(10L, received.path("balance").asLong());
        assertEquals("HAPPY", jdbc.sql("SELECT mood FROM pets WHERE owner_user_id=?").param(owner.id()).query(String.class).single());
        jdbc.sql("UPDATE pets SET mood='NORMAL' WHERE owner_user_id=?").param(owner.id()).update();
        assertEquals(received.path("run"), content(send(claim(endpoint, owner, id))).path("run"));
        assertEquals("NORMAL", jdbc.sql("SELECT mood FROM pets WHERE owner_user_id=?").param(owner.id()).query(String.class).single());
    }

    private void assertTravelJournal(String api, Account owner, Account other, JdbcClient jdbc) throws Exception {
        String journal = api + "/travel-journal";
        var recent = content(send(request(journal, owner).GET().build()));
        assertEquals(3, recent.path("entries").size());
        assertEquals("mountain", recent.at("/entries/0/destination/code").asText());
        assertEquals("park", recent.at("/entries/2/destination/code").asText());
        assertEquals(0, content(send(request(journal, other).GET().build())).path("entries").size());
        assertEquals(400, send(request(journal + "?before=" + recent.at("/entries/0/id").asText(), other).GET().build()).statusCode());

        jdbc.sql("""
            INSERT INTO work_runs (id, user_id, started_at, finishes_at, claimed_at, reward, activity_kind, souvenir_item_code)
            SELECT gen_random_uuid(), ?, now()-interval '2 hours', now()-interval '1 hour', now()-interval '30 minutes',
                0, 'travel', 'travel_postcard' FROM generate_series(1, 9)
            """).param(owner.id()).update();
        var first = content(send(request(journal, owner).GET().build()));
        var second = content(send(request(journal + "?before=" + first.path("nextCursor").asText(), owner).GET().build()));
        assertEquals(8, first.path("entries").size());
        assertEquals(4, second.path("entries").size());
        var ids = new java.util.HashSet<>(first.path("entries").findValuesAsText("id"));
        ids.addAll(second.path("entries").findValuesAsText("id"));
        assertEquals(12, ids.size());
        assertTrue(second.path("nextCursor").isNull());
    }

    private void assertMilestones(String api, Account owner, Account other, JdbcClient jdbc) throws Exception {
        String milestones = api + "/milestones";
        var before = content(send(request(milestones, owner).GET().build()));
        assertEquals(3, before.at("/entries/2/progress").asInt());
        assertEquals(1, before.at("/entries/1/progress").asInt());
        assertEquals(409, send(request(milestones + "/collector/claim", other).POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode());
        assertEquals(409, send(request(milestones + "/studious/claim", owner).POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode());

        var claim = request(milestones + "/collector/claim", owner).POST(HttpRequest.BodyPublishers.noBody()).build();
        var first = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
        for (var reply : java.util.List.of(first.get(), second.get())) {
            var result = content(reply);
            assertEquals(6L, result.path("balance").asLong());
            assertTrue(result.at("/entries/2/claimed").asBoolean());
        }
        jdbc.sql("UPDATE pets SET growth=12 WHERE owner_user_id=?").param(owner.id()).update();
        var level = content(send(request(milestones + "/growing/claim", owner).POST(HttpRequest.BodyPublishers.noBody()).build()));
        assertEquals(10L, level.path("balance").asLong());
        assertTrue(level.at("/entries/0/claimed").asBoolean());
        assertEquals(2L, jdbc.sql("SELECT count(*) FROM wallet_entries WHERE user_id=? AND kind='milestone_reward'")
            .param(owner.id()).query(Long.class).single());
    }

    private void assertDestination(String endpoint, Account owner, JdbcClient jdbc, String destination,
                                   String souvenir, int minutes) throws Exception {
        UUID id = UUID.randomUUID();
        assertEquals(400, send(start(endpoint, owner, id, "travel", "unknown")).statusCode());
        assertEquals(400, send(start(endpoint, owner, id, "study", destination)).statusCode());
        var started = content(send(start(endpoint, owner, id, "travel", destination)));
        var run = started.path("run");
        assertEquals(souvenir, run.path("souvenirItemCode").asText());
        assertEquals(minutes, Duration.between(java.time.Instant.parse(run.path("startedAt").asText()),
            java.time.Instant.parse(run.path("finishesAt").asText())).toMinutes());
        assertEquals(run, content(send(start(endpoint, owner, id, "travel", destination))).path("run"));
        String otherDestination = destination.equals("park") ? "seaside" : "park";
        assertEquals("REQUEST_ID_REUSED", json.readTree(send(start(endpoint, owner, id, "travel", otherDestination)).body())
            .path("code").asText());
        finish(jdbc, id);
        assertEquals("ready", content(send(request(endpoint, owner).GET().build())).path("status").asText());
        assertConcurrentClaims(endpoint, owner, id);
        assertEquals(1, jdbc.sql("SELECT quantity FROM inventories WHERE user_id=? AND item_code=?")
            .params(owner.id(), souvenir).query(Integer.class).single());
    }

    private static void finish(JdbcClient jdbc, UUID id) {
        jdbc.sql("""
            UPDATE work_runs SET started_at=now()-interval '13 minutes', finishes_at=now()-interval '1 minute'
            WHERE id=?
            """).param(id).update();
    }

    private void assertConcurrentClaims(String endpoint, Account owner, UUID id) throws Exception {
        var first = http.sendAsync(claim(endpoint, owner, id), HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(claim(endpoint, owner, id), HttpResponse.BodyHandlers.ofString());
        var claimed = content(first.get());
        assertEquals("claimed", claimed.path("status").asText());
        assertEquals(claimed.path("run"), content(second.get()).path("run"));
        assertEquals(0L, claimed.path("balance").asLong());
    }

    private Account register(String api) throws Exception {
        String name = "work_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String body = json.createObjectNode().put("username", name).put("password", UUID.randomUUID().toString()).toString();
        var response = send(request(api + "/auth/register", null).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build());
        assertEquals(201, response.statusCode(), response.body());
        String cookie = response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        return new Account(UUID.fromString(json.readTree(response.body()).path("userId").asText()), cookie);
    }

    private HttpRequest start(String url, Account account, UUID key) {
        return start(url, account, key, null);
    }

    private HttpRequest start(String url, Account account, UUID key, String kind) {
        return start(url, account, key, kind, null);
    }

    private HttpRequest start(String url, Account account, UUID key, String kind, String destination) {
        var body = json.createObjectNode().put("requestId", key.toString());
        if (kind != null) body.put("kind", kind);
        if (destination != null) body.put("destination", destination);
        return request(url, account).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers
            .ofString(body.toString())).build();
    }

    private HttpRequest claim(String url, Account account, UUID id) {
        return request(url + "/" + id + "/claim", account).POST(HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest.Builder request(String url, Account account) {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12));
        return account == null ? request : request.header("Cookie", account.cookie());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode content(HttpResponse<String> response) throws Exception {
        assertTrue(response.statusCode() >= 200 && response.statusCode() < 300, response.body());
        return json.readTree(response.body());
    }

    private record Account(UUID id, String cookie) {
    }

    @Test
    void countsClaimedLessonsAndPaysTheUnlockedShiftOnce() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            String endpoint = api + "/activities";
            Account owner = register(api);
            UUID shift = UUID.randomUUID();
            var payload = json.createObjectNode().put("kind", "work").put("program", "plaza_shift").put("requestId", shift.toString()).toString();
            var startShift = request(endpoint, owner).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
            var rejected = send(startShift);
            assertEquals(409, rejected.statusCode());
            assertEquals("TRAINING_REQUIRED", json.readTree(rejected.body()).path("code").asText());
            var jdbc = app.getBean(JdbcClient.class);
            for (int lesson = 1; lesson <= 3; lesson++) {
                UUID id = UUID.randomUUID();
                assertEquals(lesson - 1, content(send(start(endpoint, owner, id, "study"))).at("/training/completedLessons").asInt());
                jdbc.sql("UPDATE work_runs SET started_at=now()-interval '9 minutes', finishes_at=now()-interval '1 minute' WHERE id=?")
                    .param(id).update();
                var claim = postRequest(endpoint + "/" + id + "/claim", owner);
                assertEquals(lesson, content(send(claim)).at("/training/completedLessons").asInt());
                assertEquals(lesson, content(send(claim)).at("/training/completedLessons").asInt());
            }
            assertEquals(0, content(send(request(endpoint, register(api)).GET().build())).at("/training/completedLessons").asInt());
            var started = content(send(startShift)).path("run");
            assertEquals("plaza_shift", started.path("program").asText());
            assertEquals(9, started.path("reward").asInt());
            assertEquals(started, content(send(startShift)).path("run"));
            assertEquals(409, send(start(endpoint, owner, shift, "work")).statusCode());
            jdbc.sql("UPDATE work_runs SET started_at=now()-interval '9 minutes', finishes_at=now()-interval '1 minute' WHERE id=?")
                .param(shift).update();
            var claim = postRequest(endpoint + "/" + shift + "/claim", owner);
            var first = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
            var retry = http.sendAsync(claim, HttpResponse.BodyHandlers.ofString());
            assertEquals(9, content(first.get()).path("balance").asInt());
            assertEquals(9, content(retry.get()).path("balance").asInt());
        }
    }
}
