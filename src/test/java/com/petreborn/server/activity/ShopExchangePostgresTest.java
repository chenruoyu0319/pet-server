package com.petreborn.server.activity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "PET_DB_URL", matches = ".+")
class ShopExchangePostgresTest {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(12);
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void exchangesAtomicallyAndKeepsRetriesConsistentWithTheCurrentBag() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            Account player = register(api);
            String shop = api + "/shop";
            String exchange = shop + "/exchange";
            String pet = api + "/pets/" + player.petId();

            assertEquals(401, get(shop, null).statusCode());
            var catalog = body(get(shop, player), 200);
            assertEquals(0, catalog.get("balance").asLong());
            assertEquals(9, catalog.get("offers").size());
            String soap = exchangeKey(UUID.randomUUID(), "soap_basic");
            assertEquals("INSUFFICIENT_BALANCE", body(send(post(exchange, player, soap)), 409).get("code").asText());

            UUID id = UUID.randomUUID();
            body(send(post(api + "/work", player, requestId(id))), 200);
            JdbcClient jdbc = app.getBean(JdbcClient.class);
            jdbc.sql("""
                UPDATE work_runs SET started_at=now()-interval '6 minutes', finishes_at=now()-interval '1 minute'
                WHERE id=?
                """).param(id).update();
            assertEquals(6, body(send(post(api + "/work/" + id + "/claim", player, "{}")), 200).get("balance").asLong());

            var first = http.sendAsync(post(exchange, player, soap), HttpResponse.BodyHandlers.ofString());
            var retry = http.sendAsync(post(exchange, player, soap), HttpResponse.BodyHandlers.ofString());
            var bought = body(first.get(15, TimeUnit.SECONDS), 200);
            assertEquals(bought, body(retry.get(15, TimeUnit.SECONDS), 200));
            assertEquals(3, bought.get("balance").asLong());
            assertEquals(6, quantity(bought.get("inventory"), "soap_basic"));

            String changed = exchangeKey(UUID.fromString(bought.get("receipt").get("requestId").asText()), "food_basic");
            assertEquals("REQUEST_ID_REUSED", body(send(post(exchange, player, changed)), 409).get("code").asText());
            var food = body(send(post(exchange, player, exchangeKey(UUID.randomUUID(), "food_basic"))), 200);
            assertEquals(1, food.get("balance").asLong());
            assertEquals(11, quantity(food.get("inventory"), "food_basic"));

            var fed = body(send(post(pet + "/feed", player, requestId(UUID.randomUUID()))), 200);
            assertEquals(80, fed.get("pet").get("satiety").asInt());
            var refreshed = body(send(post(exchange, player, soap)), 200);
            assertEquals(bought.get("receipt"), refreshed.get("receipt"));
            assertEquals(1, refreshed.get("balance").asLong());
            assertEquals(10, quantity(refreshed.get("inventory"), "food_basic"));
            assertEquals(6, quantity(refreshed.get("inventory"), "soap_basic"));
            assertEquals(2L, jdbc.sql("SELECT count(*) FROM wallet_entries WHERE user_id=? AND kind='item_exchange'")
                .param(player.userId()).query(Long.class).single());
            assertSupplies(exchange, pet, player, jdbc);
            assertWalletHistory(api, player, jdbc);
            assertFavoriteSupplies(api, player);
            assertPond(api, player, jdbc);
        }
    }

    private void assertPond(String api, Account player, JdbcClient jdbc) throws Exception {
        String url = api + "/pond";
        var other = register(api);
        assertEquals(401, get(url, null).statusCode());
        assertEquals(1, quantity(body(get(url, player), 200).path("inventory"), "pond_fry"));
        UUID id = UUID.randomUUID();
        var stocked = body(send(post(url, player, requestId(id))), 200);
        assertEquals(id.toString(), stocked.at("/fish/id").asText());
        assertEquals(0, quantity(body(send(post(url, player, requestId(id))), 200).path("inventory"), "pond_fry"));
        assertEquals("POND_OCCUPIED", body(send(post(url, player, requestId(UUID.randomUUID()))), 409).path("code").asText());
        assertTrue(body(get(url, other), 200).path("fish").isNull());
        String harvest = url + "/" + id + "/harvest";
        assertEquals(404, send(post(harvest, other, "{}")).statusCode());
        assertEquals("FISH_GROWING", body(send(post(harvest, player, "{}")), 409).path("code").asText());
        jdbc.sql("UPDATE pond_fish SET stocked_at=now()-interval '6 minutes',ready_at=now()-interval '1 minute' WHERE user_id=? AND id=?")
            .params(player.userId(), id).update();
        var a = http.sendAsync(post(harvest, player, "{}"), HttpResponse.BodyHandlers.ofString());
        var b = http.sendAsync(post(harvest, player, "{}"), HttpResponse.BodyHandlers.ofString());
        for (var response : java.util.List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))) {
            var result = body(response, 200);
            assertTrue(result.path("fish").isNull());
            assertEquals(1, quantity(result.path("inventory"), "pond_carp"));
        }
    }

    private void assertFavoriteSupplies(String api, Account player) throws Exception {
        String url = api + "/inventory/favorites";
        assertEquals(401, get(url, null).statusCode());
        assertEquals(0, body(get(url, player), 200).size());
        Account other = register(api);
        var add = request(url + "/food_stew", player).header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString("{\"favorite\":true}")).build();
        assertEquals(204, send(add).statusCode());
        assertEquals(204, send(add).statusCode());
        var favorites = body(get(url, player), 200);
        assertEquals(1, favorites.size());
        assertEquals("food_stew", favorites.get(0).asText());
        assertEquals(0, body(get(url, other), 200).size());
        var invalid = request(url + "/travel_postcard", player).header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString("{\"favorite\":true}")).build();
        assertEquals(400, send(invalid).statusCode());
        var remove = request(url + "/food_stew", player).header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString("{\"favorite\":false}")).build();
        assertEquals(204, send(remove).statusCode());
        assertEquals(0, body(get(url, player), 200).size());
    }

    private void assertWalletHistory(String api, Account player, JdbcClient jdbc) throws Exception {
        String url = api + "/wallet/history";
        assertEquals(401, get(url, null).statusCode());
        var history = body(get(url, player), 200);
        assertEquals(1L, history.path("balance").asLong());
        assertTrue(history.path("entries").findValuesAsText("label").contains("打工奖励"));
        assertTrue(history.path("entries").findValuesAsText("label").contains("兑换暖汤"));
        assertEquals(4, history.path("entries").size());

        jdbc.sql("""
            INSERT INTO wallet_entries (user_id, kind, source_id, delta)
            SELECT ?, 'test_reward', 'seed-' || n, 1 FROM generate_series(1, 18) AS n
            """).param(player.userId()).update();
        jdbc.sql("UPDATE wallets SET balance=balance+18 WHERE user_id=?").param(player.userId()).update();
        var first = body(get(url, player), 200);
        assertEquals(19L, first.path("balance").asLong());
        assertEquals(15, first.path("entries").size());
        String more = url + "?before=" + first.path("nextCursor").asText();
        var next = body(get(more, player), 200);
        assertEquals(7, next.path("entries").size());
        assertTrue(next.path("nextCursor").isNull());
        var sources = new java.util.HashSet<>(first.path("entries").findValuesAsText("sourceId"));
        sources.addAll(next.path("entries").findValuesAsText("sourceId"));
        assertEquals(22, sources.size());
        assertEquals("INVALID_WALLET_CURSOR", body(get(more, register(api)), 400).path("code").asText());
    }

    private void assertSupplies(String exchange, String pet, Account player, JdbcClient jdbc) throws Exception {
        var recipe = post(exchange, player, exchangeKey(UUID.randomUUID(), "food_porridge"));
        var first = http.sendAsync(recipe, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(recipe, HttpResponse.BodyHandlers.ofString());
        var cooked = body(first.get(15, TimeUnit.SECONDS), 200);
        assertEquals(cooked, body(second.get(15, TimeUnit.SECONDS), 200));
        assertEquals(1, cooked.path("balance").asLong());
        assertEquals(2, cooked.at("/receipt/ingredient/quantity").asInt());
        assertEquals(8, quantity(cooked.path("inventory"), "food_basic"));
        assertEquals(1, quantity(cooked.path("inventory"), "food_porridge"));

        jdbc.sql("UPDATE inventories SET quantity=2 WHERE user_id=? AND item_code='food_basic'").param(player.userId()).update();
        var competeA = http.sendAsync(post(exchange, player, exchangeKey(UUID.randomUUID(), "food_porridge")), HttpResponse.BodyHandlers.ofString());
        var competeB = http.sendAsync(post(exchange, player, exchangeKey(UUID.randomUUID(), "food_porridge")), HttpResponse.BodyHandlers.ofString());
        var replies = java.util.List.of(competeA.get(15, TimeUnit.SECONDS), competeB.get(15, TimeUnit.SECONDS));
        assertEquals(1L, replies.stream().filter(response -> response.statusCode() == 200).count());
        assertEquals("INSUFFICIENT_INGREDIENTS", body(replies.stream().filter(response -> response.statusCode() == 409).findFirst().orElseThrow(), 409).path("code").asText());

        jdbc.sql("UPDATE wallets SET balance=4 WHERE user_id=?").param(player.userId()).update();
        var bought = body(send(post(exchange, player, exchangeKey(UUID.randomUUID(), "food_stew"))), 200);
        assertEquals(1, bought.path("balance").asLong());
        assertEquals(1, quantity(bought.path("inventory"), "food_stew"));
        jdbc.sql("UPDATE pets SET satiety=30, last_settled_at=now() WHERE id=?").param(player.petId()).update();
        var usedPorridge = body(send(post(pet + "/feed", player, exchangeKey(UUID.randomUUID(), "food_porridge"))), 200);
        assertEquals(60, usedPorridge.at("/pet/satiety").asInt());
        assertEquals(1, quantity(usedPorridge.path("inventory"), "food_porridge"));
        var usedStew = body(send(post(pet + "/feed", player, exchangeKey(UUID.randomUUID(), "food_stew"))), 200);
        assertEquals(95, usedStew.at("/pet/satiety").asInt());
        assertEquals(0, quantity(usedStew.path("inventory"), "food_stew"));
        assertEquals(0, quantity(usedStew.path("inventory"), "food_basic"));
    }

    private String exchangeKey(UUID id, String itemCode) {
        return json.createObjectNode().put("requestId", id.toString()).put("itemCode", itemCode).toString();
    }

    private static int quantity(JsonNode inventory, String itemCode) {
        for (JsonNode item : inventory) {
            if (item.get("itemCode").asText().equals(itemCode)) {
                return item.get("quantity").asInt();
            }
        }
        throw new AssertionError("Missing item " + itemCode);
    }

    private Account register(String api) throws Exception {
        String name = "shop_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String credentials = json.createObjectNode().put("username", name).put("password", UUID.randomUUID().toString()).toString();
        var response = send(post(api + "/auth/register", null, credentials));
        var payload = body(response, 201);
        return new Account(UUID.fromString(payload.get("userId").asText()), UUID.fromString(payload.get("petId").asText()),
            response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0]);
    }

    private String requestId(UUID id) {
        return json.createObjectNode().put("requestId", id.toString()).toString();
    }

    private HttpResponse<String> get(String path, Account account) throws Exception {
        return send(request(path, account).GET().build());
    }

    private HttpRequest post(String path, Account account, String payload) {
        return request(path, account).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
    }

    private HttpRequest.Builder request(String url, Account account) {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT);
        return account == null ? request : request.header("Cookie", account.cookie());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode body(HttpResponse<String> response, int status) throws Exception {
        assertEquals(status, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    private record Account(UUID userId, UUID petId, String cookie) {
    }
}

