package com.petreborn.server.activity;

import com.petreborn.server.auth.AccountController;
import com.petreborn.server.auth.AccountService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1/collections")
class CollectionController {
    private final AccountService accounts;
    private final CollectionService sets;

    CollectionController(AccountService accounts, CollectionService sets) {
        this.accounts = accounts;
        this.sets = sets;
    }

    @GetMapping
    ResponseEntity<CollectionService.View> get(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie) {
        return reply(sets.get(accounts.requireAccount(cookie).userId()));
    }

    @PostMapping("/{code}/claim")
    ResponseEntity<CollectionService.View> claim(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                                 @PathVariable String code) {
        return reply(sets.claim(accounts.requireAccount(cookie).userId(), code));
    }

    private static ResponseEntity<CollectionService.View> reply(CollectionService.View view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
