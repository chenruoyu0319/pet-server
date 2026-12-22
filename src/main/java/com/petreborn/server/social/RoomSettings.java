package com.petreborn.server.social;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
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
class RoomSettings {
    private static final Set<String> BACKDROPS = Set.of("warm", "garden");
    private static final Set<String> LIGHTING = Set.of("day", "lamplight", "moonlight");

    private final JdbcClient jdbc;
    private final SocialService social;
    private final ApplicationEventPublisher events;

    RoomSettings(JdbcClient jdbc, SocialService social, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.social = social;
        this.events = events;
    }

    @Transactional
    public View save(UUID actor, UUID roomId, Request requested) {
        social.requireRoomOwner(actor, roomId, "只有房主可以更改小屋设置");
        if (requested.revision() == null || requested.revision() < 0 || requested.visitsOpen() == null
                || requested.backdrop() == null || !BACKDROPS.contains(requested.backdrop())
                || requested.lighting() == null || !LIGHTING.contains(requested.lighting())) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_ROOM_SETTINGS", "请检查小屋外观和访问选项");
        }
        var current = jdbc.sql("""
            SELECT backdrop, lighting, visits_open, settings_revision FROM rooms WHERE id = ? FOR UPDATE
            """).param(roomId).query((row, number) -> view(row)).single();
        var proposal = new View(requested.backdrop(), requested.lighting(), requested.visitsOpen(), current.revision());
        if (current.equals(proposal) && requested.revision() <= current.revision()) return current;
        if (requested.revision() != current.revision()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "ROOM_SETTINGS_CHANGED", "小屋设置已更新，请按最新设置重试");
        }
        var saved = jdbc.sql("""
            UPDATE rooms SET backdrop = ?, lighting = ?, visits_open = ?, settings_revision = settings_revision + 1
            WHERE id = ? RETURNING backdrop, lighting, visits_open, settings_revision
            """).params(proposal.backdrop(), proposal.lighting(), proposal.visitsOpen(), roomId)
            .query((row, number) -> view(row)).single();
        events.publishEvent(new Changed(roomId, actor, saved));
        return saved;
    }

    static View view(ResultSet row) throws SQLException {
        return new View(row.getString("backdrop"), row.getString("lighting"), row.getBoolean("visits_open"),
            row.getLong("settings_revision"));
    }

    record View(String backdrop, String lighting, boolean visitsOpen, long revision) {}

    record Request(String backdrop, String lighting, Boolean visitsOpen, Long revision) {}

    record Changed(UUID roomId, UUID ownerId, View settings) {}
}
