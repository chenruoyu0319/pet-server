package com.petreborn.server.activity;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.pet.PetService;
import com.petreborn.server.social.SocialService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class GiftService {
    private static final List<String> ALLOWED_ITEMS = List.of("food_basic", "soap_basic", "food_stew", "food_porridge");
    private static final int DAILY_LIMIT = 3;
    private static final ZoneId DAY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String GIFTS = """
        SELECT g.sender_id, g.recipient_id, g.request_id, g.item_code, d.display_name, g.sent_at,
               sender.nickname AS sender_name, recipient.nickname AS recipient_name
        FROM friend_gifts g JOIN users sender ON sender.id = g.sender_id
        JOIN users recipient ON recipient.id = g.recipient_id JOIN item_definitions d ON d.item_code = g.item_code
        """;

    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final SocialService social;
    private final PetService pets;

    GiftService(JdbcClient jdbc, Wallet wallet, SocialService social, PetService pets) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.social = social;
        this.pets = pets;
    }

    @Transactional(readOnly = true)
    public Mailbox inbox(UUID userId) {
        List<Entry> recent = jdbc.sql(GIFTS + """
            WHERE g.sender_id = :user OR g.recipient_id = :user
            ORDER BY g.sent_at DESC, g.sender_id DESC, g.request_id DESC LIMIT 30
            """).param("user", userId).query((row, number) -> map(row)).list();
        return new Mailbox(remaining(userId, LocalDate.now(DAY_ZONE)), ALLOWED_ITEMS, recent, pets.inventory(userId));
    }

    @Transactional
    public Mailbox send(UUID sender, UUID recipient, UUID requestId, String itemCode) {
        if (recipient == null || requestId == null || itemCode == null || !ALLOWED_ITEMS.contains(itemCode)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_GIFT", "请选择好友和可赠送的照料道具");
        }
        social.requireAcceptedFriend(sender, recipient);
        if (sender.toString().compareTo(recipient.toString()) < 0) {
            wallet.lock(sender);
            wallet.lock(recipient);
        } else {
            wallet.lock(recipient);
            wallet.lock(sender);
        }
        var prior = jdbc.sql(GIFTS + "WHERE g.sender_id = ? AND g.request_id = ?")
            .params(sender, requestId).query((row, number) -> map(row)).optional();
        if (prior.isPresent()) {
            var gift = prior.get();
            if (!gift.recipientId().equals(recipient) || !gift.itemCode().equals(itemCode)) {
                throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号已用于其他赠礼");
            }
            return inbox(sender);
        }
        var now = Instant.now().atZone(DAY_ZONE);
        if (remaining(sender, now.toLocalDate()) == 0) {
            throw new ApiFailure(HttpStatus.CONFLICT, "GIFT_LIMIT_REACHED", "今天的赠礼次数已用完");
        }
        int changed = jdbc.sql("""
            UPDATE inventories SET quantity = quantity - 1 WHERE user_id = ? AND item_code = ? AND quantity > 0
            """).params(sender, itemCode).update();
        if (changed != 1) {
            throw new ApiFailure(HttpStatus.CONFLICT, "ITEM_UNAVAILABLE", "背包里的道具不够");
        }
        jdbc.sql("""
            INSERT INTO inventories (user_id, item_code, quantity) VALUES (?, ?, 1)
            ON CONFLICT (user_id, item_code) DO UPDATE SET quantity = inventories.quantity + 1
            """).params(recipient, itemCode).update();
        jdbc.sql("""
            INSERT INTO friend_gifts (sender_id, recipient_id, request_id, item_code, sent_at) VALUES (?, ?, ?, ?, ?)
            """).params(sender, recipient, requestId, itemCode, now.toOffsetDateTime()).update();
        return inbox(sender);
    }

    private int remaining(UUID sender, LocalDate day) {
        int sent = jdbc.sql("SELECT count(*) FROM friend_gifts WHERE sender_id = ? AND sent_at >= ? AND sent_at < ?")
            .params(sender, day.atStartOfDay(DAY_ZONE).toOffsetDateTime(), day.plusDays(1).atStartOfDay(DAY_ZONE).toOffsetDateTime())
            .query(Integer.class).single();
        return Math.max(0, DAILY_LIMIT - sent);
    }

    private static Entry map(ResultSet row) throws SQLException {
        return new Entry(row.getObject("request_id", UUID.class), row.getObject("sender_id", UUID.class), row.getString("sender_name"),
            row.getObject("recipient_id", UUID.class), row.getString("recipient_name"), row.getString("item_code"),
            row.getString("display_name"), row.getObject("sent_at", OffsetDateTime.class).toInstant());
    }

    record Mailbox(int remaining, List<String> allowedItems, List<Entry> entries, List<PetService.InventoryItem> inventory) {
    }

    record Entry(UUID requestId, UUID senderId, String senderName, UUID recipientId, String recipientName,
                 String itemCode, String itemName, Instant sentAt) {
    }
}
