package com.petreborn.server.activity;

import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@Profile("postgres")
class Wallet {
    private final JdbcClient jdbc;

    Wallet(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long lock(UUID userId) {
        jdbc.sql("INSERT INTO wallets (user_id) VALUES (?) ON CONFLICT DO NOTHING").param(userId).update();
        return jdbc.sql("SELECT balance FROM wallets WHERE user_id = ? FOR UPDATE")
            .param(userId).query(Long.class).single();
    }

    boolean hasEntry(UUID userId, String kind, String sourceId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM wallet_entries WHERE user_id=? AND kind=? AND source_id=?)")
            .params(userId, kind, sourceId).query(Boolean.class).single();
    }

    void change(UUID userId, String kind, String sourceId, long delta) {
        jdbc.sql("INSERT INTO wallet_entries (user_id,kind,source_id,delta) VALUES (?,?,?,?)")
            .params(userId, kind, sourceId, delta).update();
        jdbc.sql("UPDATE wallets SET balance = balance + ? WHERE user_id = ?")
            .params(delta, userId).update();
    }
}
