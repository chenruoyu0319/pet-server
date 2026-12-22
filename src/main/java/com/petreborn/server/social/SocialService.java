package com.petreborn.server.social;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
public class SocialService {
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;

    public SocialService(JdbcClient jdbc, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.events = events;
    }

    public List<Friend> friends(UUID actor) {
        return jdbc.sql("""
            SELECT u.id, u.username, u.nickname,
                CASE WHEN f.accepted_at IS NOT NULL THEN 'accepted'
                     WHEN f.requested_by = :actor THEN 'outgoing'
                     ELSE 'incoming' END AS status,
                CASE WHEN f.accepted_at IS NOT NULL AND r.visits_open THEN r.id END AS room_id
            FROM friendships f
            JOIN users u ON u.id = CASE WHEN f.user_low_id = :actor THEN f.user_high_id ELSE f.user_low_id END
            JOIN rooms r ON r.owner_user_id = u.id
            WHERE f.user_low_id = :actor OR f.user_high_id = :actor
            ORDER BY u.username
            """).param("actor", actor)
            .query((row, number) -> new Friend(row.getObject("id", UUID.class), row.getString("username"),
                row.getString("nickname"), row.getString("status"), row.getObject("room_id", UUID.class)))
            .list();
    }

    @Transactional
    public Friend request(UUID actor, String username) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[a-z0-9_]{3,32}")) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_USERNAME", "请输入好友的用户名");
        }
        UUID other = jdbc.sql("SELECT id FROM users WHERE username = ?").param(normalized)
            .query(UUID.class).optional()
            .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "找不到该玩家"));
        Pair pair = pair(actor, other);
        int created = jdbc.sql("""
            INSERT INTO friendships (user_low_id, user_high_id, requested_by)
            VALUES (?, ?, ?) ON CONFLICT DO NOTHING
            """).params(pair.low(), pair.high(), actor).update();
        if (created > 0) events.publishEvent(new FriendshipChanged(actor, other));
        return friend(actor, other);
    }

    @Transactional
    public Friend accept(UUID actor, UUID other) {
        Pair pair = pair(actor, other);
        int updated = jdbc.sql("""
            UPDATE friendships SET accepted_at = now()
            WHERE user_low_id = ? AND user_high_id = ? AND requested_by = ? AND accepted_at IS NULL
            """).params(pair.low(), pair.high(), other).update();
        if (updated == 0) {
            boolean accepted = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM friendships WHERE user_low_id=? AND user_high_id=? AND requested_by=? AND accepted_at IS NOT NULL)
                """).params(pair.low(), pair.high(), other).query(Boolean.class).single();
            if (!accepted) throw new ApiFailure(HttpStatus.NOT_FOUND, "FRIEND_REQUEST_NOT_FOUND", "找不到可接受的好友申请");
        } else {
            events.publishEvent(new FriendshipChanged(actor, other));
        }
        return friend(actor, other);
    }

    public Room room(UUID actor, UUID roomId) {
        return jdbc.sql("""
            SELECT r.id, u.id AS owner_id, u.nickname, p.id AS pet_id, r.badge_code, r.badge_revision,
                   r.backdrop, r.lighting, r.visits_open, r.settings_revision
            FROM rooms r JOIN users u ON u.id = r.owner_user_id
            JOIN pets p ON p.owner_user_id = r.owner_user_id
            WHERE r.id = :room AND (
                r.owner_user_id = :actor OR (r.visits_open AND EXISTS (
                    SELECT 1 FROM friendships f
                    WHERE f.user_low_id = LEAST(r.owner_user_id, CAST(:actor AS uuid))
                      AND f.user_high_id = GREATEST(r.owner_user_id, CAST(:actor AS uuid))
                      AND f.accepted_at IS NOT NULL
                ))
            )
            """).param("room", roomId).param("actor", actor)
            .query((row, number) -> new Room(row.getObject("id", UUID.class),
                row.getObject("owner_id", UUID.class), row.getString("nickname"),
                row.getObject("pet_id", UUID.class), row.getString("badge_code"), row.getLong("badge_revision"), RoomSettings.view(row))).optional()
            .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "找不到可访问的小屋"));
    }

    public void requireAcceptedFriend(UUID actor, UUID other) {
        var relationship = pair(actor, other);
        boolean accepted = jdbc.sql("""
            SELECT EXISTS (SELECT 1 FROM friendships WHERE user_low_id = ? AND user_high_id = ? AND accepted_at IS NOT NULL)
            """).params(relationship.low(), relationship.high()).query(Boolean.class).single();
        if (!accepted) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "FRIEND_REQUIRED", "只可以向已接受的好友赠礼");
        }
    }

    void requireRoomOwner(UUID actor, UUID roomId, String error) {
        if (!room(actor, roomId).ownerId().equals(actor)) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "ROOM_OWNER_REQUIRED", error);
        }
    }

    private Friend friend(UUID actor, UUID other) {
        return friends(actor).stream().filter(friend -> friend.userId().equals(other)).findFirst()
            .orElseThrow(() -> new IllegalStateException("Friendship disappeared during the transaction"));
    }

    private static Pair pair(UUID a, UUID b) {
        if (a.equals(b)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "SELF_FRIENDSHIP", "不能添加自己为好友");
        }
        return a.toString().compareTo(b.toString()) < 0 ? new Pair(a, b) : new Pair(b, a);
    }

    public record Friend(UUID userId, String username, String nickname, String status, UUID roomId) {
    }

    record FriendshipChanged(UUID first, UUID second) {}

    public record CooperationChanged(UUID first, UUID second) {}

    public record Room(UUID roomId, UUID ownerId, String ownerNickname, UUID petId, String badgeCode, long badgeRevision,
                       RoomSettings.View settings) {
    }

    private record Pair(UUID low, UUID high) {
    }
}
