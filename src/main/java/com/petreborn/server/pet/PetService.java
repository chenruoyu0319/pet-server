package com.petreborn.server.pet;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petreborn.server.api.ApiFailure;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
public class PetService {
    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;

    public PetService(JdbcClient jdbc, ObjectMapper json, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.json = json;
        this.events = events;
    }

    @Transactional
    public PetView getPet(UUID ownerId, UUID petId) {
        PetState current = lockPet(ownerId, petId);
        return view(petId, settlePet(petId, current, Instant.now()));
    }

    @Transactional
    public ReturnView reviewReturn(UUID ownerId, UUID petId) {
        PetState current = lockPet(ownerId, petId);
        Instant now = Instant.now();
        PetState settled = settlePet(petId, current, now);
        String readyActivity = jdbc.sql("""
            SELECT activity_kind FROM work_runs
            WHERE user_id = ? AND claimed_at IS NULL AND finishes_at <= ?
            """).params(ownerId, now.atOffset(ZoneOffset.UTC)).query(String.class).optional().orElse(null);
        return new ReturnView(view(petId, settled), settled.growth() - current.growth(),
            current.satiety() - settled.satiety(), readyActivity);
    }

    @Transactional(readOnly = true)
    public FirstDay firstDay(UUID ownerId, UUID petId) {
        return jdbc.sql("""
            SELECT CASE
                WHEN u.created_at + interval '24 hours' <= now() THEN 'hidden'
                WHEN NOT EXISTS (SELECT 1 FROM pet_action_records a WHERE a.pet_id = p.id) THEN 'care'
                WHEN NOT EXISTS (SELECT 1 FROM work_runs w WHERE w.user_id = u.id) THEN 'start_activity'
                WHEN NOT EXISTS (SELECT 1 FROM work_runs w WHERE w.user_id = u.id AND w.claimed_at IS NOT NULL) THEN 'finish_activity'
                ELSE 'complete'
            END AS step, u.created_at + interval '24 hours' AS expires_at
            FROM users u JOIN pets p ON p.owner_user_id = u.id WHERE u.id = ? AND p.id = ?
            """).params(ownerId, petId).query((row, number) -> new FirstDay(row.getString("step"),
                row.getObject("expires_at", OffsetDateTime.class).toInstant())).single();
    }

    @Transactional
    public PetView importGuestSave(UUID ownerId, UUID petId, GuestImport request) {
        if (request.requestId() == null || request.dirty() == null
                || !List.of("normal", "happy").contains(Objects.toString(request.mood(), ""))) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_GUEST_SAVE", "单机存档格式不正确");
        }
        PetState current = lockPet(ownerId, petId);
        var previous = jdbc.sql("SELECT request_id, mood, dirty FROM guest_save_imports WHERE pet_id = ?")
            .param(petId).query((row, number) -> new GuestImport(row.getObject("request_id", UUID.class),
                row.getString("mood"), row.getBoolean("dirty"))).optional();
        if (previous.isPresent()) {
            if (!previous.get().equals(request)) {
                throw new ApiFailure(HttpStatus.CONFLICT, "GUEST_SAVE_ALREADY_IMPORTED", "此宠物已经导入过单机存档");
            }
            return view(petId, settlePet(petId, current, Instant.now()));
        }

        PetState settled = PetCareRules.settle(current, Instant.now());
        PetState merged = new PetState(settled.satiety(), PetState.Mood.valueOf(request.mood().toUpperCase(Locale.ROOT)),
            request.dirty(), settled.growth(), settled.lastSettledAt(), settled.hungryTicks(),
            request.dirty() && settled.dirty() ? settled.dirtyTicks() : 0);
        updatePet(petId, merged);
        jdbc.sql("INSERT INTO guest_save_imports (pet_id, request_id, mood, dirty) VALUES (?, ?, ?, ?)")
            .params(petId, request.requestId(), request.mood(), request.dirty()).update();
        return view(petId, merged);
    }

    private PetState settlePet(UUID petId, PetState current, Instant now) {
        PetState settled = PetCareRules.settle(current, now);
        if (settled != current) {
            updatePet(petId, settled);
        }
        return settled;
    }

    @Transactional(readOnly = true)
    public List<InventoryItem> inventory(UUID ownerId) {
        return jdbc.sql("""
            SELECT i.item_code, d.display_name, i.quantity
            FROM inventories i JOIN item_definitions d ON d.item_code = i.item_code
            WHERE i.user_id = ? ORDER BY i.item_code
            """).param(ownerId)
            .query((row, number) -> new InventoryItem(
                row.getString("item_code"), row.getString("display_name"), row.getInt("quantity"))).list();
    }

    @Transactional(readOnly = true)
    public List<String> favoriteSupplies(UUID ownerId) {
        return jdbc.sql("SELECT item_code FROM favorite_supplies WHERE user_id = ? ORDER BY item_code")
            .param(ownerId).query(String.class).list();
    }

    @Transactional
    public void changeFavorite(UUID ownerId, String itemCode, boolean favorite) {
        if (PetFood.find(itemCode) == null && !Action.CLEAN.itemCode.equals(itemCode)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_ITEM", "该道具无法添加到常用照料");
        }
        if (favorite) {
            jdbc.sql("INSERT INTO favorite_supplies (user_id, item_code) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(ownerId, itemCode).update();
        } else {
            jdbc.sql("DELETE FROM favorite_supplies WHERE user_id = ? AND item_code = ?").params(ownerId, itemCode).update();
        }
    }

    @Transactional
    public CareResult care(UUID ownerId, UUID petId, Action action, CareRequest request) {
        if (request == null || request.requestId() == null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "REQUEST_ID_REQUIRED", "请提供操作编号");
        }
        String itemCode = request.itemCode() == null ? action.itemCode : request.itemCode();
        PetFood food = action == Action.FEED ? PetFood.find(itemCode) : null;
        boolean invalidItem = action == Action.FEED ? food == null : !Objects.equals(action.itemCode, itemCode);
        if (invalidItem
                || (request.quantity() != null && (itemCode == null || request.quantity() != 1))) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_ITEM", "本次照料不支持该道具或数量");
        }

        PetState current = lockPet(ownerId, petId);
        String actionCode = action.name().toLowerCase(Locale.ROOT);
        var prior = jdbc.sql("""
            SELECT action, item_code, result::text AS result FROM pet_action_records
            WHERE pet_id = ? AND request_id = ?
            """).params(petId, request.requestId())
            .query((row, number) -> new PriorCare(
                row.getString("action"), row.getString("item_code"), row.getString("result"))).optional();
        if (prior.isPresent()) {
            PriorCare record = prior.get();
            if (!record.action().equals(actionCode) || !Objects.equals(record.itemCode(), itemCode)) {
                throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号已用于其他照料");
            }
            return decode(record.result());
        }

        PetState settled = PetCareRules.settle(current, Instant.now());
        PetState result = apply(action, settled, food);
        if (itemCode != null) {
            int affected = jdbc.sql("""
                UPDATE inventories SET quantity = quantity - 1
                WHERE user_id = ? AND item_code = ? AND quantity > 0
                """).params(ownerId, itemCode).update();
            if (affected != 1) {
                throw new ApiFailure(HttpStatus.CONFLICT, "ITEM_UNAVAILABLE", "背包里的道具用完了");
            }
        }
        updatePet(petId, result);
        var response = new CareResult(request.requestId(), view(petId, result), inventory(ownerId));
        jdbc.sql("""
            INSERT INTO pet_action_records (pet_id, request_id, action, item_code, result)
            VALUES (?, ?, ?, ?, CAST(? AS jsonb))
            """).params(petId, request.requestId(), actionCode, itemCode, encode(response)).update();
        events.publishEvent(new PetCareEvent(ownerId, petId, actionCode));
        return response;
    }

    private static PetState apply(Action action, PetState state, PetFood food) {
        return switch (action) {
            case FEED -> {
                if (state.satiety() == 100) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "PET_FULL", "已经吃饱了");
                }
                yield PetCareRules.feed(state, food);
            }
            case CLEAN -> {
                if (!state.dirty()) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "PET_ALREADY_CLEAN", "已经很干净了");
                }
                yield PetCareRules.clean(state);
            }
            case PLAY -> PetCareRules.play(state);
        };
    }

    private PetState lockPet(UUID ownerId, UUID petId) {
        return jdbc.sql("""
            SELECT satiety, mood, dirty, growth, last_settled_at, hungry_ticks, dirty_ticks FROM pets
            WHERE id = ? AND owner_user_id = ? FOR UPDATE
            """).params(petId, ownerId).query((row, number) -> state(row)).optional()
            .orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "PET_NOT_FOUND", "找不到这只宠物"));
    }

    private static PetState state(ResultSet row) throws SQLException {
        return new PetState(row.getInt("satiety"), PetState.Mood.valueOf(row.getString("mood")),
            row.getBoolean("dirty"), row.getLong("growth"),
            row.getObject("last_settled_at", OffsetDateTime.class).toInstant(),
            row.getInt("hungry_ticks"), row.getInt("dirty_ticks"));
    }

    private void updatePet(UUID petId, PetState state) {
        jdbc.sql("""
            UPDATE pets SET satiety = ?, mood = ?, dirty = ?, growth = ?, last_settled_at = ?, hungry_ticks = ?, dirty_ticks = ?
            WHERE id = ?
            """).params(state.satiety(), state.mood().name(), state.dirty(), state.growth(),
                state.lastSettledAt().atOffset(ZoneOffset.UTC), state.hungryTicks(), state.dirtyTicks(), petId).update();
    }

    private static PetView view(UUID petId, PetState state) {
        return new PetView(petId, state.satiety(), state.mood().name().toLowerCase(Locale.ROOT),
            state.dirty(), state.growth(), state.lastSettledAt(), PetCareRules.isHungry(state), state.hungryTicks(), state.dirtyTicks());
    }

    private String encode(CareResult response) {
        try {
            return json.writeValueAsString(response);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot store care result", exception);
        }
    }

    private CareResult decode(String stored) {
        try {
            return json.readValue(stored, CareResult.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot read care result", exception);
        }
    }

    public enum Action {
        FEED("food_basic"), CLEAN("soap_basic"), PLAY(null);

        private final String itemCode;

        Action(String itemCode) {
            this.itemCode = itemCode;
        }
    }

    public record PetView(UUID petId, int satiety, String mood, boolean dirty, long growth,
                          Instant lastSettledAt, boolean hungry, int hungryTicks, int dirtyTicks) {
        @JsonProperty(value = "growthProgress", access = JsonProperty.Access.READ_ONLY)
        public GrowthProgress growthProgress() {
            return GrowthProgress.from(growth);
        }
    }

    public record InventoryItem(String itemCode, String displayName, int quantity) {
    }

    public record ReturnView(PetView pet, long growthGained, int satietyLost, String readyActivity) {
    }

    public record FirstDay(String step, Instant expiresAt) {}

    public record GuestImport(UUID requestId, String mood, Boolean dirty) {
    }

    public record CareRequest(UUID requestId, String itemCode, Integer quantity) {
    }

    public record CareResult(UUID requestId, PetView pet, List<InventoryItem> inventory) {
    }

    private record PriorCare(String action, String itemCode, String result) {
    }
}
