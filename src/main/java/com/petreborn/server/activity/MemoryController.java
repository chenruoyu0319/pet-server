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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1/memory")
class MemoryController {
    private final AccountService accounts;
    private final MemoryGame games;

    MemoryController(AccountService accounts, MemoryGame games) {
        this.accounts = accounts;
        this.games = games;
    }

    @GetMapping
    ResponseEntity<Current> current(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie) {
        return reply(new Current(games.current(user(cookie)).orElse(null)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<MemoryGame.View> start(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                          @RequestBody Start request) {
        return reply(games.start(user(cookie), request.requestId()));
    }

    @PostMapping(path = "/{id}/flip", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<MemoryGame.View> flip(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                         @PathVariable UUID id, @RequestBody Flip request) {
        return reply(games.flip(user(cookie), id, request.requestId(), request.card(), request.revision()));
    }

    @PostMapping("/{id}/end")
    ResponseEntity<MemoryGame.View> end(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                        @PathVariable UUID id) {
        return reply(games.end(user(cookie), id));
    }

    @GetMapping("/history")
    ResponseEntity<MemoryGame.History> history(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie) {
        return reply(games.history(user(cookie)));
    }

    private UUID user(String cookie) {
        return accounts.requireAccount(cookie).userId();
    }

    private static <T> ResponseEntity<T> reply(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    record Start(UUID requestId) {
    }

    record Flip(UUID requestId, Integer card, Integer revision) {
    }

    record Current(MemoryGame.View game) {
    }
}
