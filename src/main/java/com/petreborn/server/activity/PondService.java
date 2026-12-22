package com.petreborn.server.activity;

import java.time.Instant;
import java.time.OffsetDateTime;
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
class PondService {
    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final PetService pets;

    PondService(JdbcClient jdbc, Wallet wallet, PetService pets) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.pets = pets;
    }

    @Transactional(readOnly = true)
    public View get(UUID user) {
        Instant now = jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
        Fish fish = jdbc.sql("SELECT id, ready_at FROM pond_fish WHERE user_id=? AND harvested_at IS NULL")
            .param(user).query((row, index) -> new Fish(row.getObject("id", UUID.class),
                row.getObject("ready_at", OffsetDateTime.class).toInstant())).optional().orElse(null);
        return new View(now, fish, pets.inventory(user));
    }

    @Transactional
    public View stock(UUID user, UUID id) {
        if (id == null) throw new ApiFailure(HttpStatus.BAD_REQUEST, "REQUEST_ID_REQUIRED", "请提供操作编号");
        wallet.lock(user);
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM pond_fish WHERE user_id=? AND id=?)")
            .params(user, id).query(Boolean.class).single()) return get(user);
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM pond_fish WHERE user_id=? AND harvested_at IS NULL)")
            .param(user).query(Boolean.class).single()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "POND_OCCUPIED", "鱼位已经有鱼了");
        }
        int fed = jdbc.sql("UPDATE inventories SET quantity=quantity-1 WHERE user_id=? AND item_code='pond_fry' AND quantity>0")
            .param(user).update();
        if (fed == 0) throw new ApiFailure(HttpStatus.CONFLICT, "NO_FISH_FRY", "背包里没有鱼苗");
        jdbc.sql("INSERT INTO pond_fish (user_id,id,stocked_at,ready_at) VALUES (?,?,now(),now()+interval '5 minutes')")
            .params(user,id).update();
        return get(user);
    }

    @Transactional
    public View harvest(UUID user, UUID id) {
        wallet.lock(user);
        var row = jdbc.sql("""
            SELECT harvested_at IS NOT NULL AS harvested, ready_at <= now() AS ready FROM pond_fish WHERE user_id=? AND id=?
            """).params(user,id).query((result, index) -> new HarvestState(result.getBoolean("harvested"), result.getBoolean("ready")))
            .optional().orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "FISH_NOT_FOUND", "这条鱼不在你的鱼塘里"));
        if (row.harvested()) return get(user);
        if (!row.ready()) throw new ApiFailure(HttpStatus.CONFLICT, "FISH_GROWING", "小鲤鱼还没长大");
        jdbc.sql("UPDATE pond_fish SET harvested_at=now() WHERE user_id=? AND id=?").params(user,id).update();
        jdbc.sql("""
            INSERT INTO inventories (user_id,item_code,quantity) VALUES (?, 'pond_carp', 1)
            ON CONFLICT (user_id,item_code) DO UPDATE SET quantity=inventories.quantity+1
            """).param(user).update();
        return get(user);
    }

    private record HarvestState(boolean harvested, boolean ready) {}
    record Fish(UUID id, Instant readyAt) {}
    record View(Instant serverTime, Fish fish, List<PetService.InventoryItem> inventory) {}
}
