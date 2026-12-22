package com.petreborn.server.social;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.pet.PetService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class RoomFurniture {
    private static final Set<String> SLOTS = Set.of("left", "middle", "right", "far_left", "far_right");
    private static final Set<String> ITEMS = Set.of("furniture_lamp", "furniture_cushion", "furniture_plant", "furniture_radio");
    private static final int PRESET_LIMIT = 8;

    private final JdbcClient jdbc;
    private final SocialService social;
    private final PetService pets;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;

    RoomFurniture(JdbcClient jdbc, SocialService social, PetService pets, ApplicationEventPublisher events, ObjectMapper json) {
        this.jdbc = jdbc;
        this.social = social;
        this.pets = pets;
        this.events = events;
        this.json = json;
    }

    Layout get(UUID actor, UUID roomId) {
        social.room(actor, roomId);
        return snapshot(roomId);
    }

    Layout snapshot(UUID roomId) {
        return jdbc.sql("""
            SELECT r.furniture_revision, f.slot, f.item_code
            FROM rooms r LEFT JOIN room_furniture f ON f.room_id = r.id
            WHERE r.id = ? ORDER BY f.slot
            """).param(roomId).query(rows -> {
                if (!rows.next()) throw roomNotFound();
                long revision = rows.getLong("furniture_revision");
                var placements = new ArrayList<Placement>();
                do {
                    String slot = rows.getString("slot");
                    if (slot != null) placements.add(new Placement(slot, rows.getString("item_code")));
                } while (rows.next());
                return new Layout(revision, List.copyOf(placements));
            });
    }

    @Transactional
    public Layout save(UUID actor, UUID roomId, Layout requested) {
        requireOwner(actor, roomId);
        List<Placement> placements = validate(requested);
        long revision = lockRoom(roomId);
        Layout current = snapshot(roomId);
        boolean unchanged = current.placements().equals(placements) && requested.revision() <= revision;
        if (!unchanged) requireRevision(requested.revision(), revision);
        checkOwnership(actor, placements);
        if (unchanged) return current;

        jdbc.sql("DELETE FROM room_furniture WHERE room_id = ?").param(roomId).update();
        for (var placement : placements) {
            jdbc.sql("INSERT INTO room_furniture (room_id, slot, item_code) VALUES (?, ?, ?)")
                .params(roomId, placement.slot(), placement.itemCode()).update();
        }
        long nextRevision = jdbc.sql("""
            UPDATE rooms SET furniture_revision = furniture_revision + 1 WHERE id = ? RETURNING furniture_revision
            """).param(roomId).query(Long.class).single();
        var saved = new Layout(nextRevision, placements);
        events.publishEvent(new Changed(roomId, actor, saved));
        return saved;
    }

    @Transactional(readOnly = true)
    public List<Preset> presets(UUID actor, UUID roomId) {
        requireOwner(actor, roomId);
        return jdbc.sql("""
            SELECT id, name, placements::text AS placements FROM room_furniture_presets
            WHERE room_id = ? AND removed_at IS NULL ORDER BY created_at DESC, id
            """).param(roomId).query((row, number) -> new Preset(row.getObject("id", UUID.class),
                row.getString("name"), decode(row.getString("placements")))).list();
    }

    @Transactional
    public Preset savePreset(UUID actor, UUID roomId, UUID id, PresetRequest request) {
        requireOwner(actor, roomId);
        String name = request.name() == null ? "" : request.name().strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 24 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_PRESET_NAME", "方案名需为 1–24 个可显示字符");
        }
        List<Placement> placements = validate(new Layout(request.revision(), request.placements()));
        long revision = lockRoom(roomId);
        var prior = jdbc.sql("""
            SELECT name, placements::text AS placements, removed_at IS NOT NULL AS removed
            FROM room_furniture_presets WHERE room_id = ? AND id = ?
            """).params(roomId, id).query((row, number) -> new StoredPreset(
                new Preset(id, row.getString("name"), decode(row.getString("placements"))), row.getBoolean("removed"))).optional();
        var view = new Preset(id, name, placements);
        if (prior.isPresent()) {
            if (prior.get().removed()) {
                throw new ApiFailure(HttpStatus.CONFLICT, "PRESET_REMOVED", "此方案已经删除");
            }
            if (!prior.get().preset().equals(view)) {
                throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号已用于其他布置方案");
            }
            return view;
        }
        requireRevision(request.revision(), revision);
        checkOwnership(actor, placements);
        var existing = jdbc.sql("""
            SELECT count(*) AS total, count(*) FILTER (WHERE lower(name) = lower(?)) AS matching
            FROM room_furniture_presets WHERE room_id = ? AND removed_at IS NULL
            """).params(name, roomId).query((row, number) -> new PresetCount(row.getInt("total"), row.getInt("matching"))).single();
        if (existing.matching() != 0) {
            throw new ApiFailure(HttpStatus.CONFLICT, "PRESET_NAME_TAKEN", "此方案名已存在");
        }
        if (existing.total() >= PRESET_LIMIT) {
            throw new ApiFailure(HttpStatus.CONFLICT, "PRESET_LIMIT_REACHED", "每间小屋最多保存 8 套布置方案");
        }
        jdbc.sql("INSERT INTO room_furniture_presets (room_id, id, name, placements) VALUES (?, ?, ?, CAST(? AS jsonb))")
            .params(roomId, id, name, encode(placements)).update();
        return view;
    }

    @Transactional
    public void removePreset(UUID actor, UUID roomId, UUID id) {
        requireOwner(actor, roomId);
        lockRoom(roomId);
        jdbc.sql("UPDATE room_furniture_presets SET removed_at = now() WHERE room_id = ? AND id = ? AND removed_at IS NULL")
            .params(roomId, id).update();
    }

    private void requireOwner(UUID actor, UUID roomId) {
        social.requireRoomOwner(actor, roomId, "只有房主可以布置小屋");
    }

    private long lockRoom(UUID roomId) {
        return jdbc.sql("SELECT furniture_revision FROM rooms WHERE id = ? FOR UPDATE")
            .param(roomId).query(Long.class).optional().orElseThrow(RoomFurniture::roomNotFound);
    }

    private static void requireRevision(long requested, long current) {
        if (requested != current) {
            throw new ApiFailure(HttpStatus.CONFLICT, "FURNITURE_LAYOUT_CHANGED", "小屋布置已更新，请重新选择位置");
        }
    }

    private String encode(List<Placement> placements) {
        try {
            return json.writeValueAsString(placements);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot save furniture preset", failure);
        }
    }

    private List<Placement> decode(String placements) {
        try {
            return json.readValue(placements, new TypeReference<List<Placement>>() {});
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot read furniture preset", failure);
        }
    }

    private static List<Placement> validate(Layout requested) {
        if (requested.revision() == null || requested.revision() < 0 || requested.placements() == null
                || requested.placements().size() > SLOTS.size()) {
            throw invalidLayout();
        }
        var slots = new TreeMap<String, Placement>();
        for (var placement : requested.placements()) {
            if (placement == null || placement.slot() == null || !SLOTS.contains(placement.slot())
                    || placement.itemCode() == null || !ITEMS.contains(placement.itemCode())
                    || slots.putIfAbsent(placement.slot(), placement) != null) {
                throw invalidLayout();
            }
        }
        return List.copyOf(slots.values());
    }

    private void checkOwnership(UUID owner, List<Placement> placements) {
        if (placements.isEmpty()) return;
        var inventory = pets.inventory(owner);
        for (String item : ITEMS) {
            long used = placements.stream().filter(placement -> placement.itemCode().equals(item)).count();
            int owned = inventory.stream().filter(entry -> entry.itemCode().equals(item))
                .mapToInt(PetService.InventoryItem::quantity).findFirst().orElse(0);
            if (used > owned) {
                throw new ApiFailure(HttpStatus.CONFLICT, "FURNITURE_NOT_OWNED", "背包里的家具数量不足");
            }
        }
    }

    private static ApiFailure invalidLayout() {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_FURNITURE_LAYOUT", "请检查布置版本、家具和摆放位置");
    }

    private static ApiFailure roomNotFound() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "找不到可访问的小屋");
    }

    record Layout(Long revision, List<Placement> placements) {
    }

    record Placement(String slot, String itemCode) {
    }

    record Preset(UUID id, String name, List<Placement> placements) {}

    record PresetRequest(String name, Long revision, List<Placement> placements) {}

    private record StoredPreset(Preset preset, boolean removed) {}

    private record PresetCount(int total, int matching) {}

    record Changed(UUID roomId, UUID ownerId, Layout layout) {
    }
}
