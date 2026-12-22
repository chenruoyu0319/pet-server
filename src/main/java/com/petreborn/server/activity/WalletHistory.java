package com.petreborn.server.activity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class WalletHistory {
    private static final int PAGE_SIZE = 15;
    private static final String HISTORY = """
        SELECT e.kind, e.source_id, e.delta, e.created_at, d.display_name
        FROM wallet_entries e LEFT JOIN shop_exchanges x
            ON e.kind = 'item_exchange' AND x.user_id = e.user_id AND x.request_id::text = e.source_id
        LEFT JOIN item_definitions d ON d.item_code = x.item_code
        WHERE e.user_id = :user
        """;
    private static final String BEFORE = """
        AND (e.created_at, e.kind, e.source_id) < (
            SELECT created_at, kind, source_id FROM wallet_entries
            WHERE user_id = :user AND kind = :kind AND source_id = :source
        )
        """;

    private final JdbcClient jdbc;
    private final Wallet wallet;

    WalletHistory(JdbcClient jdbc, Wallet wallet) {
        this.jdbc = jdbc;
        this.wallet = wallet;
    }

    @Transactional
    public Page get(UUID user, String before) {
        Cursor cursor = before == null ? null : Cursor.decode(before);
        long balance = wallet.lock(user);
        if (cursor != null && !wallet.hasEntry(user, cursor.kind(), cursor.sourceId())) throw invalidCursor();
        var query = jdbc.sql(HISTORY + (cursor == null ? "" : BEFORE)
            + "ORDER BY e.created_at DESC, e.kind DESC, e.source_id DESC LIMIT :limit")
            .param("user", user).param("limit", PAGE_SIZE + 1);
        if (cursor != null) query.param("kind", cursor.kind()).param("source", cursor.sourceId());
        var entries = query.query((row, number) -> {
            String kind = row.getString("kind");
            return new Entry(kind, row.getString("source_id"), label(kind, row.getString("display_name")),
                row.getLong("delta"), row.getObject("created_at", OffsetDateTime.class).toInstant());
        }).list();
        if (entries.size() <= PAGE_SIZE) return new Page(balance, entries, null);
        Entry last = entries.get(PAGE_SIZE - 1);
        return new Page(balance, List.copyOf(entries.subList(0, PAGE_SIZE)), new Cursor(last.kind(), last.sourceId()).encode());
    }

    private static String label(String kind, String itemName) {
        return switch (kind) {
            case "work_reward" -> "打工奖励";
            case "daily_care_reward" -> "日常照料奖励";
            case "milestone_reward" -> "成长里程碑奖励";
            case "collection_reward" -> "收藏套装奖励";
            case "rotation_reward" -> "轮换活动奖励";
            case "memory_reward" -> "记忆配对奖励";
            case "team_care_reward" -> "好友合作奖励";
            case "item_exchange" -> itemName == null ? "道具兑换" : "兑换" + itemName;
            default -> "元宝变动";
        };
    }

    private static ApiFailure invalidCursor() {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_WALLET_CURSOR", "请从最新一页重新查看元宝流水");
    }

    private record Cursor(String kind, String sourceId) {
        private String encode() {
            return Base64.getUrlEncoder().withoutPadding().encodeToString((kind + "\n" + sourceId).getBytes(StandardCharsets.UTF_8));
        }

        private static Cursor decode(String encoded) {
            if (encoded.length() > 256) throw invalidCursor();
            String[] fields;
            try {
                fields = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8).split("\n", 2);
            } catch (IllegalArgumentException failure) {
                throw invalidCursor();
            }
            if (fields.length != 2 || !fields[0].matches("[a-z_]{1,32}") || !fields[1].matches("[a-zA-Z0-9_-]{1,64}")) {
                throw invalidCursor();
            }
            return new Cursor(fields[0], fields[1]);
        }
    }

    record Page(long balance, List<Entry> entries, String nextCursor) {
    }

    record Entry(String kind, String sourceId, String label, long delta, Instant createdAt) {
    }
}
