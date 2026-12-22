package com.petreborn.server.activity;

import java.sql.Types;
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
class ExchangeService {
    private static final List<Offer> OFFERS = List.of(
        new Offer("food_basic", "点心", 2, null),
        new Offer("soap_basic", "肥皂", 3, null),
        new Offer("furniture_lamp", "复古台灯", 5, null),
        new Offer("furniture_cushion", "格纹坐垫", 4, null),
        new Offer("furniture_plant", "陶盆绿植", 5, null),
        new Offer("furniture_radio", "木壳收音机", 6, null),
        new Offer("food_stew", "暖汤", 3, null),
        new Offer("food_porridge", "麦片粥", 0, new Ingredient("food_basic", "点心", 2)),
        new Offer("pond_fry", "小鲤鱼苗", 2, null)
    );

    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final PetService pets;

    ExchangeService(JdbcClient jdbc, Wallet wallet, PetService pets) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.pets = pets;
    }

    @Transactional
    public Catalog catalog(UUID userId) {
        return new Catalog(wallet.lock(userId), OFFERS);
    }

    @Transactional
    public Purchase exchange(UUID userId, UUID requestId, String itemCode) {
        if (requestId == null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "REQUEST_ID_REQUIRED", "请提供操作编号");
        }
        long balance = wallet.lock(userId);
        var existing = receipt(userId, requestId);
        if (existing != null) {
            if (!existing.itemCode().equals(itemCode)) {
                throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号已用于其他兑换");
            }
            return new Purchase(existing, balance, pets.inventory(userId));
        }

        Offer offer = OFFERS.stream().filter(candidate -> candidate.itemCode().equals(itemCode)).findFirst()
            .orElseThrow(() -> new ApiFailure(HttpStatus.BAD_REQUEST, "ITEM_NOT_OFFERED", "该道具目前无法兑换"));
        if (balance < offer.cost()) {
            throw new ApiFailure(HttpStatus.CONFLICT, "INSUFFICIENT_BALANCE", "元宝不足");
        }

        Ingredient ingredient = offer.ingredient();
        if (ingredient == null) {
            wallet.change(userId, "item_exchange", requestId.toString(), -offer.cost());
        } else {
            int updated = jdbc.sql("""
                UPDATE inventories SET quantity = quantity - ? WHERE user_id = ? AND item_code = ? AND quantity >= ?
                """).params(ingredient.quantity(), userId, ingredient.itemCode(), ingredient.quantity()).update();
            if (updated != 1) {
                throw new ApiFailure(HttpStatus.CONFLICT, "INSUFFICIENT_INGREDIENTS", "背包材料不足");
            }
        }
        jdbc.sql("""
            INSERT INTO inventories (user_id, item_code, quantity) VALUES (?, ?, 1)
            ON CONFLICT (user_id, item_code) DO UPDATE SET quantity = inventories.quantity + 1
            """).params(userId, itemCode).update();
        Instant at = jdbc.sql("""
            INSERT INTO shop_exchanges (user_id, request_id, item_code, cost, ingredient_code, ingredient_quantity)
            VALUES (:user, :request, :item, :cost, :ingredient, :quantity)
            RETURNING exchanged_at
            """).param("user", userId).param("request", requestId).param("item", itemCode).param("cost", offer.cost())
            .param("ingredient", ingredient == null ? null : ingredient.itemCode(), Types.VARCHAR)
            .param("quantity", ingredient == null ? null : ingredient.quantity(), Types.INTEGER)
            .query(OffsetDateTime.class).single().toInstant();
        return new Purchase(new Receipt(requestId, itemCode, offer.cost(), at, ingredient),
            balance - offer.cost(), pets.inventory(userId));
    }

    private Receipt receipt(UUID userId, UUID requestId) {
        return jdbc.sql("""
            SELECT x.item_code, x.cost, x.exchanged_at, x.ingredient_code, x.ingredient_quantity, d.display_name
            FROM shop_exchanges x LEFT JOIN item_definitions d ON d.item_code = x.ingredient_code
            WHERE x.user_id=? AND x.request_id=?
            """).params(userId, requestId).query((row, number) -> {
                String ingredientCode = row.getString("ingredient_code");
                var ingredient = ingredientCode == null ? null : new Ingredient(ingredientCode,
                    row.getString("display_name"), row.getInt("ingredient_quantity"));
                return new Receipt(requestId, row.getString("item_code"), row.getLong("cost"),
                    row.getObject("exchanged_at", OffsetDateTime.class).toInstant(), ingredient);
            }).optional().orElse(null);
    }

    record Ingredient(String itemCode, String displayName, int quantity) {
    }

    record Offer(String itemCode, String displayName, long cost, Ingredient ingredient) {
    }

    record Catalog(long balance, List<Offer> offers) {
    }

    record Receipt(UUID requestId, String itemCode, long cost, Instant exchangedAt, Ingredient ingredient) {
    }

    record Purchase(Receipt receipt, long balance, List<PetService.InventoryItem> inventory) {
    }
}
