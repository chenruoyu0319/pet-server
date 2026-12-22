package com.petreborn.server.activity;

import java.util.UUID;

import com.petreborn.server.auth.AccountController;
import com.petreborn.server.auth.AccountService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1/gifts")
class GiftController {
    private final AccountService accounts;
    private final GiftService gifts;

    GiftController(AccountService accounts, GiftService gifts) {
        this.accounts = accounts;
        this.gifts = gifts;
    }

    @GetMapping
    ResponseEntity<GiftService.Mailbox> inbox(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return reply(gifts.inbox(accounts.requireAccount(token).userId()));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<GiftService.Mailbox> send(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token, @RequestBody GiftRequest request) {
        UUID sender = accounts.requireAccount(token).userId();
        return reply(gifts.send(sender, request.recipientId(), request.requestId(), request.itemCode()));
    }

    private static ResponseEntity<GiftService.Mailbox> reply(GiftService.Mailbox mailbox) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(mailbox);
    }

    record GiftRequest(UUID recipientId, UUID requestId, String itemCode) {
    }
}
