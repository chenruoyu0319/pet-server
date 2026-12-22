package com.petreborn.server.activity;

import java.time.LocalDate;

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
@RequestMapping("/api/v1/daily-care")
class DailyCareController {
    private final AccountService accounts;
    private final DailyCareService tasks;

    DailyCareController(AccountService accounts, DailyCareService tasks) {
        this.accounts = accounts;
        this.tasks = tasks;
    }

    @GetMapping
    ResponseEntity<DailyCareService.View> get(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        var player = accounts.requireAccount(token);
        return reply(tasks.get(player.userId(), player.petId()));
    }

    @GetMapping("/calendar")
    ResponseEntity<DailyCareService.Calendar> calendar(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        var player = accounts.requireAccount(token);
        return reply(tasks.calendar(player.userId(), player.petId()));
    }

    @PostMapping(value = "/claim", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DailyCareService.View> claim(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @RequestBody Claim request) {
        var player = accounts.requireAccount(token);
        return reply(tasks.claim(player.userId(), player.petId(), request.date()));
    }

    private static <T> ResponseEntity<T> reply(T view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }

    record Claim(LocalDate date) {
    }
}
