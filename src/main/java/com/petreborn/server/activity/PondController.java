package com.petreborn.server.activity;

import java.util.UUID;

import com.petreborn.server.auth.AccountController;
import com.petreborn.server.auth.AccountService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1/pond")
class PondController {
    private final AccountService accounts;
    private final PondService pond;

    PondController(AccountService accounts, PondService pond) {
        this.accounts = accounts;
        this.pond = pond;
    }

    @GetMapping
    ResponseEntity<PondService.View> get(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie) {
        return reply(pond.get(accounts.requireAccount(cookie).userId()));
    }

    @PostMapping
    ResponseEntity<PondService.View> stock(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                          @RequestBody Stock request) {
        return reply(pond.stock(accounts.requireAccount(cookie).userId(), request.requestId()));
    }

    @PostMapping("/{id}/harvest")
    ResponseEntity<PondService.View> harvest(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                            @PathVariable UUID id) {
        return reply(pond.harvest(accounts.requireAccount(cookie).userId(), id));
    }

    private ResponseEntity<PondService.View> reply(PondService.View view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }

    record Stock(UUID requestId) {}
}
