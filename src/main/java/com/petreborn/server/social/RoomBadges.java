package com.petreborn.server.social;

import java.sql.Types;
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
class RoomBadges {
    private static final List<Requirement> BADGES = List.of(
        new Requirement("growing", "初长成", "领取步入成长期奖励", "milestone_reward"),
        new Requirement("weekend_trip", "周末旅行家", "领取周末旅行套装奖励", "collection_reward"),
        new Requirement("cozy_corner", "小屋收藏家", "领取温馨小角落套装奖励", "collection_reward")
    );

    private final JdbcClient jdbc;
    private final SocialService social;
    private final ApplicationEventPublisher events;

    RoomBadges(JdbcClient jdbc, SocialService social, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.social = social;
        this.events = events;
    }

    View get(UUID owner, UUID room) {
        social.requireRoomOwner(owner, room, "只有房主可以编辑展示徽章");
        return view(owner, room);
    }

    @Transactional
    public View select(UUID owner, UUID room, String code) {
        social.requireRoomOwner(owner, room, "只有房主可以编辑展示徽章");
        jdbc.sql("SELECT id FROM rooms WHERE id = ? FOR UPDATE").param(room).query(UUID.class).single();
        var current = view(owner, room);
        if (code != null && current.choices().stream().noneMatch(choice -> choice.code().equals(code) && choice.unlocked())) {
            throw new ApiFailure(HttpStatus.CONFLICT, "BADGE_UNAVAILABLE", "尚未解锁这枚徽章");
        }
        if (java.util.Objects.equals(current.code(), code)) return current;
        long revision = jdbc.sql("""
            UPDATE rooms SET badge_code = :code, badge_revision = badge_revision + 1 WHERE id = :room RETURNING badge_revision
            """).param("code", code, Types.VARCHAR).param("room", room).query(Long.class).single();
        events.publishEvent(new Changed(room, code, revision));
        return new View(code, revision, current.choices());
    }

    private View view(UUID owner, UUID room) {
        var earned = jdbc.sql("""
            SELECT kind || ':' || source_id FROM wallet_entries WHERE user_id = ? AND kind IN ('collection_reward', 'milestone_reward')
            """)
            .param(owner).query(String.class).list();
        var choices = BADGES.stream().map(badge -> new Choice(badge.code(), badge.label(), badge.condition(),
            earned.contains(badge.rewardType() + ":" + badge.code()))).toList();
        return jdbc.sql("SELECT badge_code, badge_revision FROM rooms WHERE id = ?").param(room)
            .query((row, number) -> new View(row.getString("badge_code"), row.getLong("badge_revision"), choices)).single();
    }

    private record Requirement(String code, String label, String condition, String rewardType) {
    }

    record Choice(String code, String label, String condition, boolean unlocked) {
    }

    record View(String code, long revision, List<Choice> choices) {
    }

    record Changed(UUID roomId, String code, long revision) {
    }
}
