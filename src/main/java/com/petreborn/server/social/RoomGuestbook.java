package com.petreborn.server.social;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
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
class RoomGuestbook {
    private static final String ENTRIES = """
        SELECT g.id, g.author_id, u.nickname, g.content, g.created_at, g.deleted_at
        FROM room_guestbook g JOIN users u ON u.id = g.author_id
        """;

    private final JdbcClient jdbc;
    private final SocialService social;
    private final ApplicationEventPublisher events;

    RoomGuestbook(JdbcClient jdbc, SocialService social, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.social = social;
        this.events = events;
    }

    List<Entry> list(UUID actor, UUID roomId) {
        social.room(actor, roomId);
        return jdbc.sql(ENTRIES + """
            WHERE g.room_id = ? AND g.deleted_at IS NULL
            ORDER BY g.read_order DESC LIMIT 30
            """).param(roomId).query((row, number) -> toEntry(row)).list();
    }

    @Transactional
    public Entry add(UUID actor, UUID roomId, UUID requestId, String message) {
        social.room(actor, roomId);
        String content = message == null ? "" : message.strip();
        if (requestId == null || content.isEmpty() || content.codePointCount(0, content.length()) > 280
                || content.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_GUESTBOOK_ENTRY", "请输入 1 到 280 个字符的留言");
        }

        lockRoom(roomId);
        var room = social.room(actor, roomId);
        int inserted = jdbc.sql("""
            INSERT INTO room_guestbook (id, room_id, author_id, request_id, content)
            VALUES (?, ?, ?, ?, ?) ON CONFLICT (room_id, author_id, request_id) DO NOTHING
            """).params(UUID.randomUUID(), roomId, actor, requestId, content).update();
        if (inserted > 0) events.publishEvent(new Changed(roomId, room.ownerId()));
        return jdbc.sql(ENTRIES + "WHERE g.room_id=? AND g.author_id=? AND g.request_id=?")
            .params(roomId, actor, requestId).query((row, number) -> {
                if (row.getObject("deleted_at") != null) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "GUESTBOOK_ENTRY_REMOVED", "这条留言已被房主移除");
                }
                Entry entry = toEntry(row);
                if (!entry.content().equals(content)) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号已用于其他留言");
                }
                return entry;
            }).single();
    }

    @Transactional
    public void remove(UUID actor, UUID roomId, UUID id) {
        social.requireRoomOwner(actor, roomId, "只有房主可以移除留言");
        int removed = jdbc.sql("UPDATE room_guestbook SET deleted_at=now() WHERE room_id=? AND id=? AND deleted_at IS NULL")
            .params(roomId, id).update();
        if (removed > 0) events.publishEvent(new Changed(roomId, actor));
    }

    Unread unread(UUID actor, UUID roomId) {
        social.requireRoomOwner(actor, roomId, "只有房主可以查看未读留言数");
        return unreadCount(actor, roomId);
    }

    @Transactional
    public Unread markRead(UUID actor, UUID roomId, UUID throughId) {
        social.requireRoomOwner(actor, roomId, "只有房主可以更新留言阅读位置");
        if (throughId == null) throw invalidReadingPosition();
        lockRoom(roomId);
        long position = jdbc.sql("SELECT read_order FROM room_guestbook WHERE room_id=? AND id=?")
            .params(roomId, throughId).query(Long.class).optional().orElseThrow(RoomGuestbook::invalidReadingPosition);
        int changed = jdbc.sql("UPDATE rooms SET guestbook_read_order=? WHERE id=? AND guestbook_read_order < ?")
            .params(position, roomId, position).update();
        if (changed > 0) events.publishEvent(new Changed(roomId, actor));
        return unreadCount(actor, roomId);
    }

    private Unread unreadCount(UUID actor, UUID roomId) {
        long count = jdbc.sql("""
            SELECT count(*) FROM room_guestbook g JOIN rooms r ON r.id = g.room_id
            WHERE r.id = ? AND g.author_id <> ? AND g.deleted_at IS NULL AND g.read_order > r.guestbook_read_order
            """).params(roomId, actor).query(Long.class).single();
        return new Unread(count);
    }

    private void lockRoom(UUID roomId) {
        jdbc.sql("SELECT id FROM rooms WHERE id = ? FOR UPDATE").param(roomId).query(UUID.class).single();
    }

    private static ApiFailure invalidReadingPosition() {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_GUESTBOOK_POSITION", "请重新载入留言簿");
    }

    private static Entry toEntry(ResultSet row) throws SQLException {
        return new Entry(row.getObject("id", UUID.class), row.getObject("author_id", UUID.class),
            row.getString("nickname"), row.getString("content"), row.getObject("created_at", OffsetDateTime.class).toInstant());
    }

    record Entry(UUID id, UUID authorId, String nickname, String content, Instant createdAt) {
    }

    record Unread(long count) {
    }

    record Changed(UUID roomId, UUID ownerId) {
    }
}
