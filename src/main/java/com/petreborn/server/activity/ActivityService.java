package com.petreborn.server.activity;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonValue;
import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.pet.GrowthProgress;
import com.petreborn.server.pet.PetService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
public class ActivityService {
    private static final List<TravelOption> DESTINATIONS = List.of(
        new TravelOption("park", "附近公园", 720, "travel_postcard", "旅行明信片"),
        new TravelOption("seaside", "海边", 960, "travel_shell", "海边贝壳"),
        new TravelOption("mountain", "山间", 1200, "travel_leaf", "山间枫叶"),
        new TravelOption("lake", "湖畔", 1440, "travel_reed", "湖畔芦苇"),
        new TravelOption("forest", "松林", 1680, "travel_pinecone", "林间松果"),
        new TravelOption("creek", "萤火溪", 1920, "travel_firefly_card", "萤火溪明信片")
    );
    private static final TravelPostcard CREEK_POSTCARD = new TravelPostcard("萤火溪来信", "晚风从溪面吹过。企鹅在石桥上停了一会儿，看着一盏盏小灯穿过芦苇。它把今晚的光收进了明信片，等你下次打开。");
    private static final Set<String> FIRST_SOUVENIRS = Set.of("travel_postcard", "travel_shell", "travel_leaf");
    private static final String PLAZA_SHIFT = "plaza_shift";
    private static final int LESSON_TARGET = 3;
    private static final int SHIFT_SECONDS = 480;
    private static final int SHIFT_REWARD = 9;

    static List<TravelOption> travelCatalog() {
        return DESTINATIONS;
    }
    private static final String RUNS = """
        SELECT id, started_at, finishes_at, reward, claimed_at, activity_kind, growth_reward, souvenir_item_code, program
        FROM work_runs
        """;

    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final PetService pets;

    public ActivityService(JdbcClient jdbc, Wallet wallet, PetService pets) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.pets = pets;
    }

    @Transactional
    public View get(UUID userId, boolean workOnly) {
        long balance = wallet.lock(userId);
        return view(userId, balance, unclaimed(userId).filter(run -> !workOnly || run.kind() == Kind.WORK).orElse(null), now(), workOnly);
    }

    public TravelJournal travelJournal(UUID userId, UUID before, String destination, LocalDate from, LocalDate through) {
        var option = destination(Kind.TRAVEL, destination);
        String itemCode = destination == null ? null : option.itemCode();
        if (!journalDate(from) || !journalDate(through) || (from != null && through != null && from.isAfter(through))) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_JOURNAL_DATE_RANGE", "请检查旅行手账的日期范围");
        }
        if (before != null && find(userId, before).filter(run -> run.kind() == Kind.TRAVEL && run.claimedAt() != null).isEmpty()) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_JOURNAL_CURSOR", "请重新打开旅行手账");
        }
        var query = jdbc.sql(RUNS + """
            WHERE user_id = :userId AND activity_kind = 'travel' AND claimed_at IS NOT NULL
              AND (CAST(:itemCode AS text) IS NULL OR souvenir_item_code = :itemCode)
              AND (CAST(:fromDate AS timestamptz) IS NULL OR claimed_at >= :fromDate)
              AND (CAST(:endDate AS timestamptz) IS NULL OR claimed_at < :endDate)
              AND (CAST(:before AS uuid) IS NULL OR (claimed_at, id) < (
                  SELECT claimed_at, id FROM work_runs WHERE id = :before AND user_id = :userId
              ))
            ORDER BY claimed_at DESC, id DESC LIMIT 9
            """).param("userId", userId).param("before", before, Types.OTHER).param("itemCode", itemCode, Types.VARCHAR)
            .param("fromDate", from == null ? null : from.atStartOfDay(DailyCareService.DAY_ZONE).toOffsetDateTime(), Types.TIMESTAMP_WITH_TIMEZONE)
            .param("endDate", through == null ? null : through.plusDays(1).atStartOfDay(DailyCareService.DAY_ZONE).toOffsetDateTime(), Types.TIMESTAMP_WITH_TIMEZONE);
        var rows = query.query((row, number) -> map(row)).list();
        List<TravelEntry> entries = rows.stream().limit(8).map(run -> {
            var visited = DESTINATIONS.stream().filter(candidate -> candidate.itemCode().equals(run.souvenirItemCode()))
                .findFirst().orElseThrow();
            return new TravelEntry(run.id(), visited, run.startedAt(), run.finishesAt(), run.claimedAt(),
                visited.code().equals("creek") ? CREEK_POSTCARD : null);
        }).toList();
        UUID next = rows.size() > entries.size() ? entries.get(entries.size() - 1).id() : null;
        return new TravelJournal(entries, next);
    }

    private static boolean journalDate(LocalDate date) {
        return date == null || (date.getYear() >= 1 && date.getYear() <= 9999);
    }

    @Transactional
    public View start(UUID userId, UUID requestId, Kind kind, String destinationCode, String program, boolean workOnly) {
        if (requestId == null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "REQUEST_ID_REQUIRED", "请提供操作编号");
        }
        TravelOption destination = destination(kind, destinationCode);
        if (program != null && (kind != Kind.WORK || !PLAZA_SHIFT.equals(program))) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_ACTIVITY_PROGRAM", "请选择有效的打工岗位");
        }
        String souvenir = destination == null ? null : destination.itemCode();
        long balance = wallet.lock(userId);
        Instant now = now();
        var repeated = find(userId, requestId);
        if (repeated.isPresent()) {
            if (repeated.get().kind() != kind || !Objects.equals(repeated.get().souvenirItemCode(), souvenir)
                || !Objects.equals(repeated.get().program(), program)) {
                throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号已用于其他活动");
            }
            return view(userId, balance, repeated.get(), now, workOnly);
        }
        if (unclaimed(userId).isPresent()) {
            throw new ApiFailure(HttpStatus.CONFLICT, workOnly ? "WORK_PENDING" : "ACTIVITY_PENDING",
                "请先完成当前活动并领取奖励");
        }
        if (program != null && lessons(userId) < LESSON_TARGET) {
            throw new ApiFailure(HttpStatus.CONFLICT, "TRAINING_REQUIRED", "完成三次学习并领取结果后即可值班");
        }
        if (destination != null) {
            if (destination.code().equals("lake")) {
                var petId = jdbc.sql("SELECT id FROM pets WHERE owner_user_id = ?").param(userId).query(UUID.class).single();
                pets.getPet(userId, petId);
            }
            var offer = offers(userId).stream().filter(option -> option.code().equals(destination.code())).findFirst().orElseThrow();
            if (offer.unlock() != null && !offer.unlock().unlocked()) {
                throw new ApiFailure(HttpStatus.CONFLICT, "DESTINATION_LOCKED", "解锁条件：" + offer.unlock().requirement());
            }
        }
        long duration = destination == null ? kind.durationSeconds : destination.durationSeconds();
        long reward = kind.yuanbao;
        if (program != null) {
            duration = SHIFT_SECONDS;
            reward = SHIFT_REWARD;
        }
        Instant finishes = now.plusSeconds(duration);
        int inserted = jdbc.sql("""
            INSERT INTO work_runs (id, user_id, started_at, finishes_at, activity_kind, reward, growth_reward, souvenir_item_code, program)
            VALUES (:id, :userId, :startedAt, :finishesAt, :kind, :reward, :growthReward, :souvenir, :program)
            ON CONFLICT (id) DO NOTHING
            """).param("id", requestId).param("userId", userId).param("startedAt", atUtc(now))
            .param("finishesAt", atUtc(finishes)).param("kind", kind.code()).param("reward", reward)
            .param("growthReward", kind.growth).param("souvenir", souvenir, Types.VARCHAR).param("program", program, Types.VARCHAR).update();
        if (inserted == 0) {
            throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号不可用");
        }
        return view(userId, balance, new Run(requestId, now, finishes, reward, null, kind, kind.growth, souvenir, program), now, workOnly);
    }

    private static TravelOption destination(Kind kind, String code) {
        if (kind != Kind.TRAVEL && code == null) return null;
        if (kind == Kind.TRAVEL && code == null) return DESTINATIONS.get(0);
        if (kind == Kind.TRAVEL) {
            for (var option : DESTINATIONS) {
                if (option.code().equals(code)) return option;
            }
        }
        throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_TRAVEL_DESTINATION", "请选择有效的旅行地点");
    }

    @Transactional
    public View claim(UUID userId, UUID id, boolean workOnly) {
        long balance = wallet.lock(userId);
        Run run = find(userId, id)
            .filter(activity -> !workOnly || activity.kind() == Kind.WORK)
            .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, workOnly ? "WORK_NOT_FOUND" : "ACTIVITY_NOT_FOUND",
                workOnly ? "找不到这轮打工" : "找不到这轮活动"));
        Instant now = now();
        if (run.claimedAt() != null) {
            return view(userId, balance, run, now, workOnly);
        }
        if (now.isBefore(run.finishesAt())) {
            throw new ApiFailure(HttpStatus.CONFLICT, workOnly ? "WORK_RUNNING" : "ACTIVITY_RUNNING",
                workOnly ? "打工还未结束" : "活动还未结束");
        }
        grant(userId, run);
        jdbc.sql("UPDATE work_runs SET claimed_at=? WHERE id=?").params(atUtc(now), id).update();
        return view(userId, balance + run.reward(),
            new Run(id, run.startedAt(), run.finishesAt(), run.reward(), now, run.kind(), run.growthReward(),
                run.souvenirItemCode(), run.program()), now, workOnly);
    }

    private void grant(UUID userId, Run run) {
        switch (run.kind()) {
            case WORK -> wallet.change(userId, "work_reward", run.id().toString(), run.reward());
            case STUDY -> {
                int updated = jdbc.sql("UPDATE pets SET growth = growth + ? WHERE owner_user_id = ?")
                    .params(run.growthReward(), userId).update();
                if (updated != 1) {
                    throw new ApiFailure(HttpStatus.NOT_FOUND, "PET_NOT_FOUND", "找不到这只宠物");
                }
            }
            case TRAVEL -> jdbc.sql("""
                INSERT INTO inventories (user_id, item_code, quantity) VALUES (?, ?, 1)
                ON CONFLICT (user_id, item_code) DO UPDATE SET quantity = inventories.quantity + 1
                """).params(userId, run.souvenirItemCode()).update();
            case REST -> {
                int updated = jdbc.sql("UPDATE pets SET mood = 'HAPPY' WHERE owner_user_id = ?")
                    .param(userId).update();
                if (updated != 1) {
                    throw new ApiFailure(HttpStatus.NOT_FOUND, "PET_NOT_FOUND", "找不到这只宠物");
                }
            }
        }
    }

    private Optional<Run> unclaimed(UUID userId) {
        return jdbc.sql(RUNS + "WHERE user_id=? AND claimed_at IS NULL")
            .param(userId).query((row, number) -> map(row)).optional();
    }

    private Optional<Run> find(UUID userId, UUID id) {
        return jdbc.sql(RUNS + "WHERE user_id=? AND id=?")
            .params(userId, id).query((row, number) -> map(row)).optional();
    }

    private static Run map(ResultSet row) throws SQLException {
        OffsetDateTime claimed = row.getObject("claimed_at", OffsetDateTime.class);
        return new Run(row.getObject("id", UUID.class), row.getObject("started_at", OffsetDateTime.class).toInstant(),
            row.getObject("finishes_at", OffsetDateTime.class).toInstant(), row.getLong("reward"),
            claimed == null ? null : claimed.toInstant(), Kind.parse(row.getString("activity_kind")),
            row.getLong("growth_reward"), row.getString("souvenir_item_code"), row.getString("program"));
    }

    private View view(UUID userId, long balance, Run run, Instant now, boolean workOnly) {
        String status = run == null ? "idle"
            : run.claimedAt() != null ? "claimed" : now.isBefore(run.finishesAt()) ? "running" : "ready";
        Training training = workOnly ? null : new Training(lessons(userId), LESSON_TARGET, SHIFT_SECONDS, SHIFT_REWARD);
        return new View(balance, status, run, now, workOnly ? List.of() : offers(userId), training);
    }

    private int lessons(UUID userId) {
        return jdbc.sql("""
            SELECT count(*) FROM (
                SELECT 1 FROM work_runs WHERE user_id=? AND activity_kind='study' AND claimed_at IS NOT NULL LIMIT ?
            ) completed
            """).params(userId, LESSON_TARGET).query(Integer.class).single();
    }

    private List<TravelOffer> offers(UUID userId) {
        long growth = jdbc.sql("SELECT growth FROM pets WHERE owner_user_id = ?").param(userId).query(Long.class).single();
        long level = GrowthProgress.from(growth).level();
        long souvenirs = pets.inventory(userId).stream()
            .filter(item -> item.quantity() > 0 && FIRST_SOUVENIRS.contains(item.itemCode())).count();
        var visited = Set.copyOf(jdbc.sql("""
            SELECT DISTINCT souvenir_item_code FROM work_runs WHERE user_id = ? AND activity_kind = 'travel'
              AND claimed_at IS NOT NULL AND souvenir_item_code IS NOT NULL
            """).param(userId).query(String.class).list());
        long creekStops = Set.of("travel_reed", "travel_pinecone").stream().filter(visited::contains).count();
        return DESTINATIONS.stream().map(option -> {
            Unlock unlock = switch (option.code()) {
                case "lake" -> Unlock.at("宠物达到 3 级", level, 3);
                case "forest" -> Unlock.at("收集附近公园、海边和山间的纪念品", souvenirs, 3);
                case "creek" -> Unlock.at("领取湖畔与松林两站的纪念品", creekStops, 2);
                default -> null;
            };
            return new TravelOffer(option.code(), option.label(), option.durationSeconds(), option.itemCode(), option.itemName(), unlock,
                visited.contains(option.itemCode()));
        }).toList();
    }

    private Instant now() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }

    private static OffsetDateTime atUtc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    public record View(long balance, String status, Run run, Instant serverTime, List<TravelOffer> destinations, Training training) {
    }

    public record TravelOption(String code, String label, long durationSeconds, String itemCode, String itemName) {
    }

    public record TravelOffer(String code, String label, long durationSeconds, String itemCode, String itemName, Unlock unlock,
                              boolean visited) {
    }

    public record Unlock(String requirement, long progress, long target, boolean unlocked) {
        private static Unlock at(String requirement, long value, long target) {
            return new Unlock(requirement, Math.min(value, target), target, value >= target);
        }
    }

    public record TravelJournal(List<TravelEntry> entries, UUID nextCursor) {
    }

    public record TravelEntry(UUID id, TravelOption destination, Instant startedAt, Instant finishesAt, Instant claimedAt,
                              TravelPostcard postcard) {
    }

    public record TravelPostcard(String title, String message) {}

    public record Run(UUID id, Instant startedAt, Instant finishesAt, long reward, Instant claimedAt,
                      Kind kind, long growthReward, String souvenirItemCode, String program) {
    }

    public record Training(int completedLessons, int requiredLessons, int shiftDurationSeconds, int shiftReward) {}

    public enum Kind {
        WORK(300, 6, 0), STUDY(480, 0, 4), TRAVEL(0, 0, 0), REST(300, 0, 0);

        private final long durationSeconds;
        private final long yuanbao;
        private final long growth;
        Kind(long durationSeconds, long yuanbao, long growth) {
            this.durationSeconds = durationSeconds;
            this.yuanbao = yuanbao;
            this.growth = growth;
        }

        @JsonValue
        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Kind parse(String code) {
            for (Kind kind : values()) {
                if (kind.code().equals(code)) return kind;
            }
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_ACTIVITY_KIND", "请选择打工、学习、旅行或休息");
        }
    }
}
