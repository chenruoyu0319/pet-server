package com.petreborn.server.social;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Profile("postgres")
class RoomChat {
    private final JdbcClient jdbc;
    private final SocialService social;

    RoomChat(JdbcClient jdbc, SocialService social) {
        this.jdbc = jdbc;
        this.social = social;
    }

    List<Message> history(UUID roomId) {
        var messages = new ArrayList<>(jdbc.sql("""
            SELECT c.id, c.sender_id, u.nickname, c.content, c.created_at
            FROM room_chat c JOIN users u ON u.id = c.sender_id
            WHERE c.room_id = ? ORDER BY c.created_at DESC, c.id DESC LIMIT 30
            """).param(roomId).query((row, number) -> new Message(row.getObject("id", UUID.class),
                row.getObject("sender_id", UUID.class), row.getString("nickname"),
                row.getString("content"), row.getObject("created_at", OffsetDateTime.class).toInstant())).list());
        Collections.reverse(messages);
        return messages;
    }

    @Transactional
    public Message add(UUID roomId, UUID sender, String nickname, String content) {
        jdbc.sql("SELECT id FROM rooms WHERE id = ? FOR UPDATE").param(roomId).query(UUID.class).optional();
        social.room(sender, roomId);
        UUID id = UUID.randomUUID();
        Instant createdAt = jdbc.sql("""
            INSERT INTO room_chat (id, room_id, sender_id, content) VALUES (?, ?, ?, ?)
            RETURNING created_at
            """).params(id, roomId, sender, content)
            .query(OffsetDateTime.class).single().toInstant();
        return new Message(id, sender, nickname, content, createdAt);
    }

    record Message(UUID id, UUID senderId, String nickname, String content, Instant createdAt) {
    }
}
