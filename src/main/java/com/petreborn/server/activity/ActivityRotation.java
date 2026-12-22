package com.petreborn.server.activity;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class ActivityRotation {
    private static final String REWARD_KIND = "rotation_reward";
    private static final String SCHEDULE = """
        SELECT code, label, activity_kind, target, reward, starts_at, ends_at, claim_until FROM activity_rotation_windows
        """;

    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final Clock clock;

    ActivityRotation(JdbcClient jdbc, Wallet wallet, ObjectProvider<Clock> clock) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Transactional
    public View get(UUID user) {
        long balance = wallet.lock(user);
        Instant now = clock.instant();
        var windows = jdbc.sql(SCHEDULE + "WHERE starts_at <= ? AND claim_until > ? ORDER BY starts_at DESC")
            .params(atUtc(now), atUtc(now)).query((row, number) -> map(row)).list();
        return new View(balance, now, windows.stream().map(window -> entry(user, window, now,
            wallet.hasEntry(user, REWARD_KIND, window.code()))).toList());
    }

    @Transactional
    public Claim claim(UUID user, String code) {
        long balance = wallet.lock(user);
        var window = jdbc.sql(SCHEDULE + "WHERE code = ?").param(code).query((row, number) -> map(row)).optional()
            .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "ROTATION_NOT_FOUND", "找不到该期活动"));
        Instant now = clock.instant();
        boolean claimed = wallet.hasEntry(user, REWARD_KIND, code);
        var entry = entry(user, window, now, claimed);
        if (claimed) return new Claim(balance, entry);
        if (!window.canClaimAt(now)) throw new ApiFailure(HttpStatus.CONFLICT, "ROTATION_CLOSED", "这期活动的领奖时间已结束或尚未开始");
        if (entry.progress() < window.target()) throw new ApiFailure(HttpStatus.CONFLICT, "ROTATION_INCOMPLETE", "这期活动的进度还没完成");
        wallet.change(user, REWARD_KIND, code, window.reward());
        return new Claim(balance + window.reward(), new Entry(window, entry.progress(), true));
    }

    private Entry entry(UUID user, Window window, Instant now, boolean claimed) {
        Instant through = now.isBefore(window.endsAt()) ? now : window.endsAt();
        long progress = jdbc.sql("""
            SELECT count(*) FROM work_runs WHERE user_id = ? AND activity_kind = ? AND claimed_at >= ? AND claimed_at < ?
            """).params(user, window.kind(), atUtc(window.startsAt()), atUtc(through)).query(Long.class).single();
        return new Entry(window, Math.min(progress, window.target()), claimed);
    }

    private static Window map(ResultSet row) throws SQLException {
        return new Window(row.getString("code"), row.getString("label"), row.getString("activity_kind"), row.getInt("target"),
            row.getLong("reward"), row.getObject("starts_at", OffsetDateTime.class).toInstant(),
            row.getObject("ends_at", OffsetDateTime.class).toInstant(), row.getObject("claim_until", OffsetDateTime.class).toInstant());
    }

    private static OffsetDateTime atUtc(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }

    record Window(String code, String label, String kind, int target, long reward, Instant startsAt, Instant endsAt, Instant claimUntil) {
        boolean canClaimAt(Instant now) {
            return !now.isBefore(startsAt) && now.isBefore(claimUntil);
        }
    }

    record Entry(Window window, long progress, boolean claimed) {
    }

    record View(long balance, Instant serverTime, List<Entry> entries) {
    }

    record Claim(long balance, Entry entry) {
    }
}
