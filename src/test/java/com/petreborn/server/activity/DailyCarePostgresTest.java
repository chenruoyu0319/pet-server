package com.petreborn.server.activity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "PET_DB_URL", matches = ".+")
class DailyCarePostgresTest {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(12);
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void keepsAdoptedNameAndEggAcrossAccountSessions() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            String name = "adopt_" + UUID.randomUUID().toString().substring(0, 8);
            var request = json.createObjectNode().put("username", name).put("password", UUID.randomUUID().toString())
                .put("petName", "阿团").put("eggChoice", "unknown");
            assertEquals("INVALID_PET_ADOPTION",
                body(send(post(api + "/auth/register", null, request.toString())), 400).path("code").asText());
            var created = body(send(post(api + "/auth/register", null, request.put("eggChoice", "blue").toString())), 201);
            assertEquals("阿团", created.path("petName").asText());
            assertEquals("blue", created.path("eggChoice").asText());
            request.remove(java.util.List.of("petName", "eggChoice"));
            var loggedIn = body(send(post(api + "/auth/login", null, request.toString())), 200);
            assertEquals(created, loggedIn);
            assertTrue(body(get(api + "/me", register(api)), 200).path("eggChoice").isNull());
        }
    }

    @Test
    void firstDayFollowsCommittedActionsForTheAuthenticatedOwner() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            String firstDay = api + "/me/first-day";
            Account owner = register(api);
            Account other = register(api);
            assertEquals(401, get(firstDay, null).statusCode());
            var initial = body(get(firstDay, owner), 200);
            assertEquals("care", initial.path("step").asText());
            assertTrue(Instant.parse(initial.path("expiresAt").asText()).isAfter(Instant.now()));
            body(send(post(api + "/pets/" + owner.petId() + "/feed", owner, actionKey())), 200);
            assertEquals("start_activity", body(get(firstDay, owner), 200).path("step").asText());
            var id = UUID.randomUUID();
            String activity = json.createObjectNode().put("kind", "work").put("requestId", id.toString()).toString();
            body(send(post(api + "/activities", owner, activity)), 200);
            assertEquals("finish_activity", body(get(firstDay, owner), 200).path("step").asText());
            assertEquals("care", body(get(firstDay, other), 200).path("step").asText());
            JdbcClient jdbc = app.getBean(JdbcClient.class);
            jdbc.sql("UPDATE work_runs SET started_at=now()-interval '6 minutes', finishes_at=now()-interval '1 minute' WHERE id=? AND user_id=?")
                .params(id, owner.userId()).update();
            body(send(post(api + "/activities/" + id + "/claim", owner, "{}")), 200);
            assertEquals("complete", body(get(firstDay, owner), 200).path("step").asText());
            jdbc.sql("UPDATE users SET created_at=now()-interval '25 hours' WHERE id=?").param(other.userId()).update();
            assertEquals("hidden", body(get(firstDay, other), 200).path("step").asText());
        }
    }

    @Test
    void countsDistinctCareAndSeparatesRewardsByShanghaiDay() throws Exception {
        try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(PetServerApplication.class)
                .profiles("postgres").properties("server.port=0").run()) {
            String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1";
            Account account = register(api);
            String path = api + "/daily-care";
            String pet = api + "/pets/" + account.petId();
            var daily = body(get(path, account), 200);
            LocalDate day = LocalDate.parse(daily.get("date").asText());
            LocalDate previousDay = day.minusDays(1);
            assertEquals(day.plusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant(),
                Instant.parse(daily.get("resetsAt").asText()));

            String claimBody = json.createObjectNode().put("date", day.toString()).toString();
            assertEquals("DAILY_INCOMPLETE", body(send(post(path + "/claim", account, claimBody)), 409).get("code").asText());

            String feed = actionKey();
            body(send(post(pet + "/feed", account, feed)), 200);
            body(send(post(pet + "/feed", account, feed)), 200);
            var progress = body(get(path, account), 200);
            assertEquals(1, progress.get("completed").size());
            assertEquals("feed", progress.get("completed").get(0).asText());

            body(send(post(pet + "/play", account, actionKey())), 200);
            body(send(post(pet + "/clean", account, actionKey())), 200);
            assertEquals(3, body(get(path, account), 200).get("completed").size());

            var first = http.sendAsync(post(path + "/claim", account, claimBody), HttpResponse.BodyHandlers.ofString());
            var retry = http.sendAsync(post(path + "/claim", account, claimBody), HttpResponse.BodyHandlers.ofString());
            for (var response : java.util.List.of(first.get(15, TimeUnit.SECONDS), retry.get(15, TimeUnit.SECONDS))) {
                var reward = body(response, 200);
                assertTrue(reward.get("claimed").asBoolean());
                assertEquals(3, reward.get("balance").asLong());
            }

            JdbcClient jdbc = app.getBean(JdbcClient.class);
            assertEquals(1L, jdbc.sql("SELECT count(*) FROM wallet_entries WHERE user_id=? AND kind='daily_care_reward'")
                .param(account.userId()).query(Long.class).single());
            var yesterdayAtNoon = previousDay.atTime(12, 0).atZone(ZoneId.of("Asia/Shanghai")).toOffsetDateTime();
            jdbc.sql("UPDATE pet_action_records SET created_at=? WHERE pet_id=?")
                .params(yesterdayAtNoon, account.petId()).update();
            jdbc.sql("UPDATE wallet_entries SET source_id=? WHERE user_id=? AND kind='daily_care_reward'")
                .params(previousDay.toString(), account.userId()).update();

            var reset = body(get(path, account), 200);
            assertEquals(0, reset.get("completed").size());
            assertFalse(reset.get("claimed").asBoolean());
            assertEquals(3, reset.get("balance").asLong());
            var midnight = day.atStartOfDay(ZoneId.of("Asia/Shanghai")).toOffsetDateTime();
            jdbc.sql("UPDATE pet_action_records SET created_at=? WHERE pet_id=? AND action='feed'")
                .params(midnight.minusSeconds(1), account.petId()).update();
            var calendar = body(get(path + "/calendar", account), 200);
            assertEquals(7, calendar.path("days").size());
            assertEquals(day.toString(), calendar.at("/days/0/date").asText());
            assertEquals(0, calendar.at("/days/0/completed").size());
            assertEquals(previousDay.toString(), calendar.at("/days/1/date").asText());
            assertEquals(3, calendar.at("/days/1/completed").size());
            assertEquals(1, calendar.at("/days/1/counts/feed").asInt());
            assertTrue(calendar.at("/days/6/counts").isEmpty());
            var restId = UUID.randomUUID();
            String rest = json.createObjectNode().put("kind", "rest").put("requestId", restId.toString()).toString();
            body(send(post(api + "/activities", account, rest)), 200);
            assertTrue(body(get(path + "/calendar", account), 200).at("/days/0/counts/rest").isMissingNode());
            jdbc.sql("UPDATE work_runs SET started_at=?, finishes_at=? WHERE id=?")
                .params(yesterdayAtNoon.minusMinutes(6), yesterdayAtNoon, restId).update();
            var report = body(get(path + "/calendar", account), 200);
            assertEquals(1, report.at("/days/1/counts/rest").asInt());
            assertEquals(3, report.at("/days/1/completed").size());
            assertEquals(day.minusDays(6).toString(), calendar.at("/days/6/date").asText());
            assertEquals(1, calendar.path("completedDays").asInt());
            assertEquals(1, calendar.path("streakDays").asInt());
            String oldClaim = json.createObjectNode().put("date", previousDay.toString()).toString();
            assertEquals("DAILY_DAY_CHANGED", body(send(post(path + "/claim", account, oldClaim)), 409).get("code").asText());
            body(send(post(pet + "/feed", account, actionKey())), 200);
            body(send(post(pet + "/play", account, actionKey())), 200);
            body(send(post(pet + "/clean", account, actionKey())), 200);
            assertEquals(6, body(send(post(path + "/claim", account, claimBody)), 200).get("balance").asLong());
            var currentCalendar = body(get(path + "/calendar", account), 200);
            assertEquals(3, currentCalendar.at("/days/0/completed").size());
            assertEquals(2, currentCalendar.path("completedDays").asInt());
            assertEquals(2, currentCalendar.path("streakDays").asInt());
            jdbc.sql("UPDATE pet_action_records SET created_at=? WHERE pet_id=? AND created_at < ?")
                .params(midnight.minusDays(2), account.petId(), midnight).update();
            var brokenStreak = body(get(path + "/calendar", account), 200);
            assertEquals(2, brokenStreak.path("completedDays").asInt());
            assertEquals(1, brokenStreak.path("streakDays").asInt());

            String milestone = api + "/milestones/care_routine/claim";
            assertEquals(409, send(post(milestone, account, "{}")).statusCode());
            jdbc.sql("""
                INSERT INTO pet_action_records (pet_id, request_id, action, item_code, result, created_at)
                SELECT pet_id, gen_random_uuid(), action, item_code, result, ?
                FROM pet_action_records WHERE pet_id = ? AND created_at >= ?
                """).params(midnight.minusDays(4), account.petId(), midnight).update();
            var habit = body(send(post(milestone, account, "{}")), 200);
            assertEquals(9L, habit.path("balance").asLong());
            assertEquals(habit, body(send(post(milestone, account, "{}")), 200));
        }
    }

    private Account register(String api) throws Exception {
        String name = "daily_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String credentials = json.createObjectNode().put("username", name).put("password", UUID.randomUUID().toString()).toString();
        var response = send(post(api + "/auth/register", null, credentials));
        var payload = body(response, 201);
        return new Account(UUID.fromString(payload.get("userId").asText()), UUID.fromString(payload.get("petId").asText()),
            response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0]);
    }

    private String actionKey() {
        return json.createObjectNode().put("requestId", UUID.randomUUID().toString()).toString();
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

