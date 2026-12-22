package com.petreborn.server.activity;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.petreborn.server.api.ApiFailure;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
public class DailyCareService {
    static final ZoneId DAY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final List<String> ACTIONS = List.of("feed", "play", "clean");
    private static final long REWARD = 3;
    private static final String REWARD_KIND = "daily_care_reward";

    private final JdbcClient jdbc;
    private final Wallet wallet;

    public DailyCareService(JdbcClient jdbc, Wallet wallet) {
        this.jdbc = jdbc;
        this.wallet = wallet;
    }

    @Transactional
    public View get(UUID userId, UUID petId) {
        long balance = wallet.lock(userId);
        return state(userId, petId, balance, today());
    }

    @Transactional(readOnly = true)
    public Calendar calendar(UUID userId, UUID petId) {
        OffsetDateTime now = databaseTime();
        LocalDate day = now.atZoneSameInstant(DAY_ZONE).toLocalDate();
        var first = day.minusDays(6);
        var end = day.plusDays(1).atStartOfDay(DAY_ZONE).toOffsetDateTime();
        var actions = jdbc.sql("""
            SELECT CAST(created_at AT TIME ZONE :zone AS date) AS care_day, action AS kind, count(*) AS times
            FROM pet_action_records WHERE pet_id = :pet AND created_at >= :first AND created_at <= :now
            GROUP BY care_day, kind
            UNION ALL
            SELECT CAST(finishes_at AT TIME ZONE :zone AS date) AS care_day, activity_kind AS kind, count(*) AS times
            FROM work_runs WHERE user_id = :owner AND finishes_at >= :first AND finishes_at <= :now
            GROUP BY care_day, kind
            """).param("zone", DAY_ZONE.getId()).param("pet", petId).param("owner", userId)
            .param("first", first.atStartOfDay(DAY_ZONE).toOffsetDateTime()).param("now", now)
            .query((row, number) -> new DayAction(row.getObject("care_day", LocalDate.class), row.getString("kind"), row.getLong("times")))
            .list();
        var counts = actions.stream().collect(Collectors.groupingBy(DayAction::date,
            Collectors.toMap(DayAction::kind, DayAction::count)));
        List<CareDay> days = IntStream.range(0, 7).mapToObj(day::minusDays).map(date -> {
            Map<String, Long> entries = counts.getOrDefault(date, Map.of());
            return new CareDay(date, ACTIONS.stream().filter(entries::containsKey).toList(), entries);
        }).toList();
        long completedDays = days.stream().filter(DailyCareService::completeDay).count();
        long streakDays = days.stream().skip(completeDay(days.get(0)) ? 0 : 1)
            .takeWhile(DailyCareService::completeDay).count();
        return new Calendar(days, end.toInstant(), completedDays, streakDays);
    }

    private static boolean completeDay(CareDay day) {
        return day.completed().size() == ACTIONS.size();
    }

    @Transactional
    public View claim(UUID userId, UUID petId, LocalDate requestedDay) {
        long balance = wallet.lock(userId);
        LocalDate day = today();
        if (!day.equals(requestedDay)) {
            throw new ApiFailure(HttpStatus.CONFLICT, "DAILY_DAY_CHANGED", "今日任务已更新，请刷新进度");
        }
        View current = state(userId, petId, balance, day);
        if (current.claimed()) {
            return current;
        }
        if (current.completed().size() != ACTIONS.size()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "DAILY_INCOMPLETE", "今天的照料任务还没做完");
        }
        wallet.change(userId, REWARD_KIND, day.toString(), REWARD);
        return new View(day, current.resetsAt(), ACTIONS, current.completed(), REWARD, true, balance + REWARD);
    }

    private View state(UUID userId, UUID petId, long balance, LocalDate day) {
        var start = day.atStartOfDay(DAY_ZONE).toOffsetDateTime();
        var end = day.plusDays(1).atStartOfDay(DAY_ZONE).toOffsetDateTime();
        List<String> rows = jdbc.sql("""
            SELECT DISTINCT action FROM pet_action_records
            WHERE pet_id=? AND created_at>=? AND created_at<?
            """).params(petId, start, end).query(String.class).list();
        List<String> completed = ACTIONS.stream().filter(rows::contains).toList();
        boolean claimed = wallet.hasEntry(userId, REWARD_KIND, day.toString());
        return new View(day, end.toInstant(), ACTIONS, completed, REWARD, claimed, balance);
    }

    private LocalDate today() {
        return databaseTime().atZoneSameInstant(DAY_ZONE).toLocalDate();
    }

    private OffsetDateTime databaseTime() {
        return jdbc.sql("SELECT now()").query((row, number) -> row.getObject(1, OffsetDateTime.class)).single();
    }

    public record View(LocalDate date, Instant resetsAt, List<String> actions, List<String> completed,
                       long reward, boolean claimed, long balance) {
    }

    public record Calendar(List<CareDay> days, Instant resetsAt, long completedDays, long streakDays) {
    }

    public record CareDay(LocalDate date, List<String> completed, Map<String, Long> counts) {
    }

    private record DayAction(LocalDate date, String kind, long count) {
    }
}
