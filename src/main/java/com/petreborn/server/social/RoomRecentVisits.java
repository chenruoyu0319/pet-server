package com.petreborn.server.social;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
@Profile("postgres")
class RoomRecentVisits {
    private final JdbcClient jdbc;
    private final SocialService social;

    RoomRecentVisits(JdbcClient jdbc, SocialService social) {
        this.jdbc = jdbc;
        this.social = social;
    }

    void record(SocialService.Room room, UUID visitor) {
        if (room.ownerId().equals(visitor)) return;
        jdbc.sql("""
            INSERT INTO room_recent_visits (room_id, visitor_id, visited_at) VALUES (?, ?, now())
            ON CONFLICT (room_id, visitor_id) DO UPDATE SET visited_at = EXCLUDED.visited_at
            WHERE room_recent_visits.visited_at <= EXCLUDED.visited_at - interval '30 minutes'
            """).params(room.roomId(), visitor).update();
    }

    List<Entry> list(UUID actor, UUID roomId) {
        social.requireRoomOwner(actor, roomId, "只有房主可以查看来访记录");
        return jdbc.sql("""
            SELECT v.visitor_id, u.nickname, CASE WHEN r.visits_open THEN r.id END AS return_room_id, v.visited_at
            FROM room_recent_visits v JOIN users u ON u.id = v.visitor_id
            JOIN rooms r ON r.owner_user_id = v.visitor_id
            JOIN friendships f ON f.user_low_id = least(v.visitor_id, CAST(:owner AS uuid))
                AND f.user_high_id = greatest(v.visitor_id, CAST(:owner AS uuid)) AND f.accepted_at IS NOT NULL
            WHERE v.room_id = :room
            ORDER BY v.visited_at DESC, v.visitor_id DESC LIMIT 20
            """).param("owner", actor).param("room", roomId).query((row, number) -> new Entry(
                row.getObject("visitor_id", UUID.class), row.getString("nickname"), row.getObject("return_room_id", UUID.class),
                row.getObject("visited_at", OffsetDateTime.class).toInstant())).list();
    }

    record Entry(UUID visitorId, String nickname, UUID roomId, Instant visitedAt) {
    }
}
