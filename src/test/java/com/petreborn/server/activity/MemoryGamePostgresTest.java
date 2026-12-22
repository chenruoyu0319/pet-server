package com.petreborn.server.activity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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
class MemoryGamePostgresTest {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void preservesFlipsScoresAndOneRewardAcrossRetries() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            String owner = register(api);
            String stranger = register(api);
            String url = api + "/memory";
            assertEquals(401, send(request(url, null).GET().build()).statusCode());
            var startKey = UUID.randomUUID();
            var started = response(post(url, owner, key(startKey)), 200);
            assertEquals(started, response(post(url, owner, key(startKey)), 200));
            assertEquals(started, response(post(url, owner, key(UUID.randomUUID())), 200));
            for (var card : started.path("cards")) assertTrue(card.path("symbol").isNull());
            String game = url + "/" + startKey;
            var jdbc = app.getBean(JdbcClient.class);
            jdbc.sql("UPDATE memory_games SET board='001122334455' WHERE id=?").param(startKey).update();
            var flip = move(0, 0);
            assertEquals(404, send(post(game + "/flip", stranger, flip)).statusCode());
            var first = response(post(game + "/flip", owner, flip), 200);
            assertEquals(0, first.at("/cards/0/symbol").asInt());
            assertTrue(first.at("/cards/1/symbol").isNull());
            assertEquals(first, response(post(game + "/flip", owner, flip), 200));
            assertEquals(first, json.readTree(send(request(url, owner).GET().build()).body()).path("game"));
            assertEquals(409, send(post(game + "/flip", owner, move(1, 0))).statusCode());
            assertEquals(400, send(post(game + "/flip", owner, move(0, 1))).statusCode());
            var mismatch = response(post(game + "/flip", owner, move(2, 1)), 200);
            assertEquals(1, mismatch.path("moves").asInt());
            assertEquals(1, mismatch.at("/cards/2/symbol").asInt());

            int revision = 2;
            for (int index = 0; index < 11; index++) {
                response(post(game + "/flip", owner, move(index, revision++)), 200);
            }
            var finishing = post(game + "/flip", owner, move(11, revision));
            var completed = response(finishing, 200);
            assertEquals("completed", completed.path("status").asText());
            assertEquals(7, completed.path("moves").asInt());
            assertEquals(2, completed.path("reward").asInt());
            assertEquals(completed, response(finishing, 200));
            var history = json.readTree(send(request(url + "/history", owner).GET().build()).body());
            assertEquals(1, history.path("recent").size());
            assertEquals(startKey.toString(), history.at("/best/id").asText());
            assertTrue(json.readTree(send(request(url + "/history", stranger).GET().build()).body()).path("recent").isEmpty());

            UUID replayId = UUID.randomUUID();
            var replay = url + "/" + replayId;
            response(post(url, owner, key(replayId)), 200);
            jdbc.sql("UPDATE memory_games SET board='001122334455' WHERE id=?").param(replayId).update();
            for (int index = 0; index < 11; index++) response(post(replay + "/flip", owner, move(index, index)), 200);
            assertEquals(0, response(post(replay + "/flip", owner, move(11, 11)), 200).path("reward").asInt());
            var aborted = response(post(url, owner, key(UUID.randomUUID())), 200).path("id").asText();
            assertEquals("ended", response(post(url + "/" + aborted + "/end", owner, "{}"), 200).path("status").asText());
            assertEquals(2, json.readTree(send(request(url + "/history", owner).GET().build()).body()).path("recent").size());
        }
    }

    private String register(String api) throws Exception {
        var input = json.createObjectNode().put("username", "memory_" + UUID.randomUUID().toString().substring(0, 8))
            .put("password", UUID.randomUUID().toString());
        var reply = send(post(api + "/auth/register", null, input.toString()));
        assertEquals(201, reply.statusCode(), reply.body());
        return reply.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
    }

    private String move(int card, int revision) {
        return json.createObjectNode().put("requestId", UUID.randomUUID().toString()).put("card", card).put("revision", revision).toString();
    }

    private String key(UUID id) { return json.createObjectNode().put("requestId", id.toString()).toString(); }

    private HttpRequest.Builder request(String url, String cookie) {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12));
        return cookie == null ? request : request.header("Cookie", cookie);
    }

    private HttpRequest post(String url, String cookie, String body) {
        return request(url, cookie).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode response(HttpRequest request, int status) throws Exception {
        var result = send(request);
        assertEquals(status, result.statusCode(), result.body());
        return json.readTree(result.body());
    }
}
