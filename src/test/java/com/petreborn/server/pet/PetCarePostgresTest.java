package com.petreborn.server.pet;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petreborn.server.PetServerApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "PET_DB_URL", matches = ".+")
class PetCarePostgresTest {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void settlesCareAndDebitsItemsOnceThroughHttpAndPostgres() throws Exception {
        var builder = new SpringApplicationBuilder(PetServerApplication.class)
            .profiles("postgres").properties("server.port=0");
        try (var app = (ServletWebServerApplicationContext) builder.run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            Owner owner = register(api);
            Owner other = register(api);
            String pet = api + "/pets/" + owner.petId();
            assertReminders(api, owner, other);

            assertEquals(401, get(pet, null).statusCode());
            assertEquals(404, get(pet, other.cookie()).statusCode());
            assertEquals(60, json.readTree(get(pet, owner.cookie()).body()).get("satiety").asInt());

            UUID key = UUID.randomUUID();
            String feed = payload(key);
            var first = http.sendAsync(post(pet + "/feed", owner.cookie(), feed), HttpResponse.BodyHandlers.ofString());
            var retry = http.sendAsync(post(pet + "/feed", owner.cookie(), feed), HttpResponse.BodyHandlers.ofString());
            var result = first.get();
            var repeated = retry.get();
            assertEquals(200, result.statusCode(), result.body());
            assertEquals(200, repeated.statusCode(), repeated.body());
            JsonNode fed = json.readTree(result.body());
            assertEquals(fed, json.readTree(repeated.body()));
            assertEquals(80, fed.get("pet").get("satiety").asInt());
            assertEquals(9, quantity(fed.get("inventory"), "food_basic"));
            JdbcClient jdbc = app.getBean(JdbcClient.class);
            jdbc.sql("""
                UPDATE pet_action_records
                SET result = jsonb_set(result, '{pet}', (result->'pet') - 'growthProgress' - 'hungryTicks' - 'dirtyTicks')
                WHERE pet_id=? AND request_id=?
                """).params(owner.petId(), key).update();
            var legacyRetry = send(post(pet + "/feed", owner.cookie(), feed));
            assertEquals(200, legacyRetry.statusCode(), legacyRetry.body());
            assertEquals(fed, json.readTree(legacyRetry.body()));

            var conflict = send(post(pet + "/play", owner.cookie(), feed));
            assertEquals(409, conflict.statusCode());
            assertEquals("REQUEST_ID_REUSED", json.readTree(conflict.body()).get("code").asText());

            var played = send(post(pet + "/play", owner.cookie(), payload(UUID.randomUUID())));
            assertEquals(200, played.statusCode(), played.body());
            assertTrue(json.readTree(played.body()).get("pet").get("dirty").asBoolean());

            var cleaned = send(post(pet + "/clean", owner.cookie(), payload(UUID.randomUUID())));
            assertEquals(200, cleaned.statusCode(), cleaned.body());
            assertEquals(4, quantity(json.readTree(cleaned.body()).get("inventory"), "soap_basic"));
            var noop = send(post(pet + "/clean", owner.cookie(), payload(UUID.randomUUID())));
            assertEquals(409, noop.statusCode());
            assertEquals(4, quantity(json.readTree(get(api + "/inventory", owner.cookie()).body()), "soap_basic"));

            jdbc.sql("UPDATE pets SET last_settled_at = now() - interval '9 hours 5 minutes' WHERE id = ?")
                .param(other.petId()).update();
            String returning = api + "/pets/" + other.petId();
            JsonNode settled = json.readTree(get(returning, other.cookie()).body());
            assertEquals(28, settled.get("satiety").asInt());
            assertEquals(12, settled.get("growth").asInt());
            assertEquals(2, settled.path("growthProgress").path("level").asInt());
            assertEquals("growing", settled.path("growthProgress").path("stage").asText());
            assertTrue(settled.get("hungry").asBoolean());
            assertEquals(settled, json.readTree(get(returning, other.cookie()).body()));

            jdbc.sql("""
                UPDATE pets SET satiety=31, dirty=true, hungry_ticks=0, dirty_ticks=0,
                    last_settled_at=now()-interval '4 hours 1 minute' WHERE id=?
                """).param(owner.petId()).update();
            var needsCare = json.readTree(get(pet, owner.cookie()).body());
            assertEquals(4, needsCare.path("hungryTicks").asInt());
            assertEquals(8, needsCare.path("dirtyTicks").asInt());
            assertEquals(needsCare, json.readTree(get(pet, owner.cookie()).body()));
            var afterClean = json.readTree(send(post(pet + "/clean", owner.cookie(), payload(UUID.randomUUID()))).body()).path("pet");
            assertEquals(4, afterClean.path("hungryTicks").asInt());
            assertEquals(0, afterClean.path("dirtyTicks").asInt());
            var stillHungry = json.readTree(send(post(pet + "/feed", owner.cookie(), payload(UUID.randomUUID()))).body()).path("pet");
            assertEquals(35, stillHungry.path("satiety").asInt());
            assertEquals(4, stillHungry.path("hungryTicks").asInt());
            var recovered = json.readTree(send(post(pet + "/feed", owner.cookie(), payload(UUID.randomUUID()))).body()).path("pet");
            assertEquals(55, recovered.path("satiety").asInt());
            assertEquals(0, recovered.path("hungryTicks").asInt());

            assertReturnReview(api, returning, other, owner, jdbc);
            assertGuestImport(api, pet, owner, other, jdbc);
        }
    }

    private void assertReminders(String api, Owner owner, Owner other) throws Exception {
        String path = api + "/me/reminders";
        assertEquals(401, get(path, null).statusCode());
        var defaults = json.readTree(get(path, owner.cookie()).body());
        assertEquals(json.readTree("{\"hunger\":true,\"cleanliness\":true,\"rest\":true}"), defaults);
        var change = request(path + "/hunger", owner.cookie()).header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString("{\"enabled\":false}")).build();
        assertEquals(200, send(change).statusCode());
        assertEquals(200, send(change).statusCode());
        assertEquals(json.readTree("{\"hunger\":false,\"cleanliness\":true,\"rest\":true}"),
            json.readTree(get(path, owner.cookie()).body()));
        assertEquals(defaults, json.readTree(get(path, other.cookie()).body()));
    }

    private void assertGuestImport(String api, String pet, Owner owner, Owner other, JdbcClient jdbc) throws Exception {
        String url = pet + "/guest-import";
        var importId = UUID.randomUUID().toString();
        var input = json.createObjectNode().put("requestId", importId).put("mood", "happy")
            .put("dirty", true).put("satiety", 100).put("growth", 999999).put("balance", 500);
        assertEquals(401, send(post(url, null, input.toString())).statusCode());
        assertEquals(404, send(post(url, other.cookie(), input.toString())).statusCode());
        assertEquals(400, send(post(url, owner.cookie(), "{\"mood\":\"bad\"}")).statusCode());
        var changedSession = request(api + "/inventory", owner.cookie())
            .header("X-Pet-Account", other.userId().toString()).GET().build();
        var blocked = send(changedSession);
        assertEquals(409, blocked.statusCode());
        assertEquals("SESSION_ACCOUNT_CHANGED", json.readTree(blocked.body()).path("code").asText());

        var before = json.readTree(get(pet, owner.cookie()).body());
        var inventory = json.readTree(get(api + "/inventory", owner.cookie()).body());
        var first = http.sendAsync(post(url, owner.cookie(), input.toString()), HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(post(url, owner.cookie(), input.toString()), HttpResponse.BodyHandlers.ofString());
        for (var result : java.util.List.of(first.get(), second.get())) {
            assertEquals(200, result.statusCode(), result.body());
            var state = json.readTree(result.body());
            assertEquals(before.get("satiety"), state.get("satiety"));
            assertEquals(before.get("growth"), state.get("growth"));
            assertEquals("happy", state.path("mood").asText());
            assertTrue(state.path("dirty").asBoolean());
        }
        assertEquals(inventory, json.readTree(get(api + "/inventory", owner.cookie()).body()));
        assertEquals(1, jdbc.sql("SELECT count(*) FROM guest_save_imports WHERE pet_id = ?")
            .param(owner.petId()).query(Integer.class).single());
        assertEquals(409, send(post(url, owner.cookie(), input.put("dirty", false).toString())).statusCode());
        assertEquals(409, send(post(url, owner.cookie(), input.put("requestId", UUID.randomUUID().toString()).toString())).statusCode());
        assertEquals(200, send(post(pet + "/clean", owner.cookie(), payload(UUID.randomUUID()))).statusCode());
        var replay = send(post(url, owner.cookie(), input.put("requestId", importId).put("dirty", true).toString()));
        assertEquals(200, replay.statusCode());
        assertEquals(false, json.readTree(replay.body()).path("dirty").asBoolean());
    }

    private void assertReturnReview(String api, String returning, Owner other, Owner owner, JdbcClient jdbc) throws Exception {
        jdbc.sql("UPDATE pets SET last_settled_at=now()-interval '3 hours 1 minute', satiety=60, growth=0 WHERE id=?")
            .param(other.petId()).update();
        UUID workId = UUID.randomUUID();
        assertEquals(200, send(post(api + "/work", other.cookie(), payload(workId))).statusCode());
        jdbc.sql("""
            UPDATE work_runs SET started_at=now()-interval '6 minutes', finishes_at=now()-interval '1 minute' WHERE id=?
            """).param(workId).update();

        String path = returning + "/return";
        assertEquals(404, send(request(path, owner.cookie()).POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode());
        var reviewRequest = request(path, other.cookie()).POST(HttpRequest.BodyPublishers.noBody()).build();
        var first = http.sendAsync(reviewRequest, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(reviewRequest, HttpResponse.BodyHandlers.ofString());
        long growth = 0;
        int satiety = 0;
        int unchanged = 0;
        for (var response : java.util.List.of(first.get(), second.get())) {
            assertEquals(200, response.statusCode(), response.body());
            var review = json.readTree(response.body());
            assertEquals("work", review.path("readyActivity").asText());
            assertEquals(48, review.at("/pet/satiety").asInt());
            assertEquals(6, review.at("/pet/growth").asLong());
            var gains = review.path("growthGained").asLong();
            var losses = review.path("satietyLost").asInt();
            growth += gains;
            satiety += losses;
            if (gains == 0 && losses == 0) unchanged++;
        }
        assertEquals(6, growth);
        assertEquals(12, satiety);
        assertEquals(1, unchanged);
    }

    private Owner register(String api) throws Exception {
        String username = "test_" + UUID.randomUUID().toString().substring(0, 12).replace("-", "");
        var body = json.createObjectNode().put("username", username).put("password", UUID.randomUUID().toString());
        var reply = send(post(api + "/auth/register", null, body.toString()));
        assertEquals(201, reply.statusCode(), reply.body());
        String cookie = reply.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        var account = json.readTree(reply.body());
        return new Owner(UUID.fromString(account.path("petId").asText()), UUID.fromString(account.path("userId").asText()), cookie);
    }

    private HttpResponse<String> get(String url, String cookie) throws Exception {
        return send(request(url, cookie).GET().build());
    }

    private HttpRequest post(String url, String cookie, String body) {
        return request(url, cookie).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpRequest.Builder request(String url, String cookie) {
        var request = HttpRequest.newBuilder(URI.create(url));
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return request;
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String payload(UUID id) {
        return json.createObjectNode().put("requestId", id.toString()).toString();
    }

    private static int quantity(JsonNode inventory, String code) {
        for (JsonNode item : inventory) {
            if (item.get("itemCode").asText().equals(code)) {
                return item.get("quantity").asInt();
            }
        }
        throw new AssertionError("Item missing: " + code);
    }

    private record Owner(UUID petId, UUID userId, String cookie) {
    }
}
