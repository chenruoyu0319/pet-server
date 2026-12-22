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
@RequestMapping("/api/v1/shop")
class ExchangeController {
    private final AccountService accounts;
    private final ExchangeService shop;

    ExchangeController(AccountService accounts, ExchangeService shop) {
        this.accounts = accounts;
        this.shop = shop;
    }

    @GetMapping
    ResponseEntity<ExchangeService.Catalog> catalog(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return reply(shop.catalog(accounts.requireAccount(token).userId()));
    }

    @PostMapping(value = "/exchange", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ExchangeService.Purchase> exchange(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @RequestBody ExchangeRequest request) {
        return reply(shop.exchange(accounts.requireAccount(token).userId(), request.requestId(), request.itemCode()));
    }

    private static <T> ResponseEntity<T> reply(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    record ExchangeRequest(UUID requestId, String itemCode) {
    }
}
