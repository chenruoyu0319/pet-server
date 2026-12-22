package com.petreborn.server.activity;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.social.SocialService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class TeamCare {
    private static final List<String> ACTIONS = List.of("feed", "clean", "play");
    private static final long REWARD = 4;
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final String REWARD_KIND = "team_care_reward";
    private static final String GOALS = """
        SELECT g.id, g.initiator_id, g.partner_id, g.accepted_at, g.declined_at, g.kind, g.expires_at,
            g.initiator_claimed, g.partner_claimed, a.nickname AS initiator_name, b.nickname AS partner_name
        FROM team_care_goals g JOIN users a ON a.id = g.initiator_id JOIN users b ON b.id = g.partner_id
        WHERE (g.initiator_id = :user OR g.partner_id = :user)
        """;

    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final SocialService social;
    private final ApplicationEventPublisher events;

    TeamCare(JdbcClient jdbc, Wallet wallet, SocialService social, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.social = social;
        this.events = events;
    }

    List<View> list(UUID user) {
        return jdbc.sql(GOALS + " ORDER BY g.created_at DESC, g.id DESC LIMIT 20").param("user", user)
            .query((row, number) -> map(row)).list().stream().map(goal -> view(user, goal)).toList();
    }

    List<View> invitations(UUID user) {
        return jdbc.sql(GOALS + """
            AND g.partner_id = :user AND g.accepted_at IS NULL AND g.declined_at IS NULL AND g.closed_at IS NULL
            AND (g.expires_at IS NULL OR g.expires_at > now())
            ORDER BY g.created_at DESC, g.id DESC
            """).param("user", user).query((row, number) -> map(row)).list().stream().map(goal -> view(user, goal))
            .filter(view -> view.status().equals("pending")).toList();
    }

    @Transactional
    public View invite(UUID user, UUID partner, UUID requestId, String kindCode) {
        if (partner == null || requestId == null) throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_TEAM_INVITE", "请选择参与的好友");
        Kind kind = Kind.parse(kindCode);
        social.requireAcceptedFriend(user, partner);
        var prior = find(user, requestId, false);
        if (prior != null) {
            if (!prior.initiator().equals(user) || !prior.partner().equals(partner) || prior.kind() != kind) {
                throw conflict("REQUEST_ID_REUSED", "邀请编号已用于其他任务");
            }
            return view(user, prior);
        }
        jdbc.sql("""
            UPDATE team_care_goals SET closed_at=expires_at WHERE closed_at IS NULL AND expires_at <= now()
            AND LEAST(initiator_id, partner_id)=LEAST(CAST(:user AS uuid), CAST(:partner AS uuid))
            AND GREATEST(initiator_id, partner_id)=GREATEST(CAST(:user AS uuid), CAST(:partner AS uuid))
            """).param("user", user).param("partner", partner).update();
        int inserted = jdbc.sql("""
            INSERT INTO team_care_goals (id, initiator_id, partner_id, invite_day, kind, expires_at)
            VALUES (?, ?, ?, ?, ?, now() + interval '48 hours')
            ON CONFLICT DO NOTHING
            """).params(requestId, user, partner, java.time.LocalDate.now(SHANGHAI), kind.code).update();
        if (inserted == 0) {
            var raced = find(user, requestId, false);
            if (raced != null && raced.initiator().equals(user) && raced.partner().equals(partner) && raced.kind() == kind) return view(user, raced);
            throw conflict("TEAM_GOAL_EXISTS", "你们已有未完成的合作，或今天已经合作过");
        }
        events.publishEvent(new SocialService.CooperationChanged(user, partner));
        return view(user, require(user, requestId));
    }

    @Transactional
    public View answer(UUID user, UUID id, Boolean accept) {
        if (accept == null) throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_TEAM_ANSWER", "请选择接受或拒绝");
        var goal = require(user, id);
        if (!goal.partner().equals(user)) throw new ApiFailure(HttpStatus.FORBIDDEN, "TEAM_RECIPIENT_REQUIRED", "只有收到邀请的好友可以回应");
        social.requireAcceptedFriend(goal.initiator(), user);
        if (goal.accepted() != null || goal.declined() != null) return view(user, goal);
        if (goal.expired()) throw conflict("TEAM_GOAL_EXPIRED", "这项合作已经到期");
        if (accept) {
            jdbc.sql("UPDATE team_care_goals SET accepted_at=now() WHERE id=?").param(id).update();
        } else {
            jdbc.sql("UPDATE team_care_goals SET declined_at=now(), closed_at=now() WHERE id=?").param(id).update();
        }
        events.publishEvent(new SocialService.CooperationChanged(goal.initiator(), goal.partner()));
        return view(user, require(user, id));
    }

    @Transactional
    public View claim(UUID user, UUID id) {
        wallet.lock(user);
        var goal = require(user, id);
        var current = view(user, goal);
        if (current.mine().claimed()) return current;
        if (current.status().equals("expired")) throw conflict("TEAM_GOAL_EXPIRED", "这项合作已经到期");
        if (!current.canClaim()) throw conflict("TEAM_GOAL_INCOMPLETE", "双方完成各自的任务后才能领奖");
        wallet.change(user, REWARD_KIND, id.toString(), REWARD);
        boolean initiatorClaimed = goal.initiatorClaimed() || goal.initiator().equals(user);
        boolean partnerClaimed = goal.partnerClaimed() || goal.partner().equals(user);
        jdbc.sql("""
            UPDATE team_care_goals SET initiator_claimed=?, partner_claimed=?,
                closed_at=CASE WHEN ? THEN now() ELSE closed_at END WHERE id=?
            """).params(initiatorClaimed, partnerClaimed, initiatorClaimed && partnerClaimed, id).update();
        return view(user, require(user, id));
    }

    private Goal find(UUID user, UUID id, boolean lock) {
        return jdbc.sql(GOALS + " AND g.id = :id" + (lock ? " FOR UPDATE OF g" : ""))
            .param("user", user).param("id", id).query((row, number) -> map(row)).optional().orElse(null);
    }

    private Goal require(UUID user, UUID id) {
        var goal = find(user, id, true);
        if (goal == null) throw new ApiFailure(HttpStatus.NOT_FOUND, "TEAM_GOAL_NOT_FOUND", "找不到该项合作");
        return goal;
    }

    private View view(UUID viewer, Goal goal) {
        String status = goal.declined() != null ? "declined" : goal.initiatorClaimed() && goal.partnerClaimed() ? "completed"
            : goal.expired() ? "expired" : goal.accepted() != null ? "active" : "pending";
        Participant initiator = new Participant(goal.initiator(), goal.initiatorName(), completed(goal.initiator(), goal), goal.initiatorClaimed());
        Participant partner = new Participant(goal.partner(), goal.partnerName(), completed(goal.partner(), goal), goal.partnerClaimed());
        boolean mine = viewer.equals(goal.initiator());
        Participant self = mine ? initiator : partner;
        Participant other = mine ? partner : initiator;
        List<String> actions = goal.kind().actions;
        boolean claim = status.equals("active") && !self.claimed() && self.completed().size() == actions.size() && other.completed().size() == actions.size();
        return new View(goal.id(), goal.kind().code, status, mine, actions, self, other, claim, REWARD, goal.expiresAt());
    }

    private List<String> completed(UUID user, Goal goal) {
        if (goal.accepted() == null) return List.of();
        String source = goal.kind() == Kind.OUTING ? """
            SELECT DISTINCT activity_kind FROM work_runs
            WHERE user_id = :user AND claimed_at >= :start AND (CAST(:expires AS timestamptz) IS NULL OR claimed_at < :expires)
            """ : """
            SELECT DISTINCT a.action FROM pet_action_records a JOIN pets p ON p.id = a.pet_id
            WHERE p.owner_user_id = :user AND a.created_at >= :start AND (CAST(:expires AS timestamptz) IS NULL OR a.created_at < :expires)
            """;
        var rows = jdbc.sql(source).param("user", user).param("start", goal.accepted())
            .param("expires", goal.expiresAt(), Types.TIMESTAMP_WITH_TIMEZONE).query(String.class).list();
        return goal.kind().actions.stream().filter(rows::contains).toList();
    }

    private static Goal map(ResultSet row) throws SQLException {
        return new Goal(row.getObject("id", UUID.class), row.getObject("initiator_id", UUID.class), row.getObject("partner_id", UUID.class),
            row.getString("initiator_name"), row.getString("partner_name"), row.getObject("accepted_at", OffsetDateTime.class),
            row.getObject("declined_at", OffsetDateTime.class), Kind.parse(row.getString("kind")), row.getObject("expires_at", OffsetDateTime.class),
            row.getBoolean("initiator_claimed"), row.getBoolean("partner_claimed"));
    }

    private static ApiFailure conflict(String code, String message) {
        return new ApiFailure(HttpStatus.CONFLICT, code, message);
    }

    private record Goal(UUID id, UUID initiator, UUID partner, String initiatorName, String partnerName,
                        OffsetDateTime accepted, OffsetDateTime declined, Kind kind, OffsetDateTime expiresAt,
                        boolean initiatorClaimed, boolean partnerClaimed) {
        boolean expired() { return expiresAt != null && !expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC)); }
    }

    private enum Kind {
        CARE("care", ACTIONS), OUTING("outing", List.of("study", "travel"));

        final String code;
        final List<String> actions;

        Kind(String code, List<String> actions) {
            this.code = code;
            this.actions = actions;
        }

        static Kind parse(String code) {
            if (code == null || "care".equals(code)) return CARE;
            if ("outing".equals(code)) return OUTING;
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_TEAM_KIND", "请选择有效的合作目标");
        }
    }

    record Participant(UUID userId, String nickname, List<String> completed, boolean claimed) {
    }

    record View(UUID id, String kind, String status, boolean initiatedByMe, List<String> actions, Participant mine, Participant friend,
                boolean canClaim, long reward, OffsetDateTime expiresAt) {
    }
}
