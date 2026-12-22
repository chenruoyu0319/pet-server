package com.petreborn.server.activity;

import java.util.List;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.pet.PetService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class MilestoneService {
    private static final String REWARD_KIND = "milestone_reward";
    private static final List<Goal> GOALS = List.of(
        new Goal("growing", "步入成长期", "达到 2 级", 2, 4),
        new Goal("studious", "勤奋学习", "完成并领取 3 次学习奖励", 3, 5),
        new Goal("collector", "旅行收藏家", "收集 3 种旅行纪念品", 3, 6),
        new Goal("care_routine", "照料成习惯", "在 3 个不同日子各完成喂食、玩耍和清洁", 3, 3)
    );

    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final PetService pets;

    MilestoneService(JdbcClient jdbc, Wallet wallet, PetService pets) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.pets = pets;
    }

    @Transactional
    public View get(UUID userId, UUID petId) {
        return view(userId, petId, wallet.lock(userId));
    }

    @Transactional
    public View claim(UUID userId, UUID petId, String code) {
        long balance = wallet.lock(userId);
        View current = view(userId, petId, balance);
        Entry entry = current.entries().stream().filter(candidate -> candidate.code().equals(code)).findFirst()
            .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "MILESTONE_NOT_FOUND", "找不到该里程碑"));
        if (entry.claimed()) return current;
        if (entry.progress() < entry.target()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "MILESTONE_INCOMPLETE", "还没达到这个里程碑");
        }
        wallet.change(userId, REWARD_KIND, code, entry.reward());
        return new View(balance + entry.reward(), current.entries().stream()
            .map(row -> row.code().equals(code) ? row.withClaimed() : row).toList());
    }

    private View view(UUID userId, UUID petId, long balance) {
        long level = pets.getPet(userId, petId).growthProgress().level();
        var activities = jdbc.sql("""
            SELECT count(*) FILTER (WHERE activity_kind = 'study') AS studies,
                count(DISTINCT souvenir_item_code) FILTER (WHERE activity_kind = 'travel') AS souvenirs
            FROM work_runs WHERE user_id = ? AND claimed_at IS NOT NULL
            """).param(userId).query((row, number) -> new Progress(level, row.getLong("studies"), row.getLong("souvenirs"))).single();
        var claimed = jdbc.sql("SELECT source_id FROM wallet_entries WHERE user_id = ? AND kind = ?")
            .params(userId, REWARD_KIND).query(String.class).list();
        long careDays = jdbc.sql("""
            SELECT count(*) FROM (
                SELECT CAST(created_at AT TIME ZONE :zone AS date) AS care_day
                FROM pet_action_records WHERE pet_id = :pet AND action IN ('feed', 'play', 'clean')
                GROUP BY care_day HAVING count(DISTINCT action) = 3 LIMIT 3
            ) AS completed_days
            """).param("zone", DailyCareService.DAY_ZONE.getId()).param("pet", petId).query(Long.class).single();
        var entries = GOALS.stream().map(goal -> {
            long progress = switch (goal.code()) {
                case "growing" -> activities.level();
                case "studious" -> activities.studies();
                case "collector" -> activities.souvenirs();
                case "care_routine" -> careDays;
                default -> throw new IllegalStateException("Unknown milestone " + goal.code());
            };
            return new Entry(goal.code(), goal.label(), goal.requirement(), Math.min(progress, goal.target()),
                goal.target(), goal.reward(), claimed.contains(goal.code()));
        }).toList();
        return new View(balance, entries);
    }

    private record Goal(String code, String label, String requirement, long target, long reward) {
    }

    private record Progress(long level, long studies, long souvenirs) {
    }

    record View(long balance, List<Entry> entries) {
    }

    record Entry(String code, String label, String requirement, long progress, long target, long reward, boolean claimed) {
        Entry withClaimed() {
            return new Entry(code, label, requirement, progress, target, reward, true);
        }
    }
}
