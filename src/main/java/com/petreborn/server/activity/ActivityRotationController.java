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
@RequestMapping("/api/v1/rotation")
class ActivityRotationController {
    private final AccountService accounts;
    private final ActivityRotation activities;

    ActivityRotationController(AccountService accounts, ActivityRotation activities) {
        this.accounts = accounts;
        this.activities = activities;
    }

    @GetMapping
    ResponseEntity<ActivityRotation.View> get(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie) {
        return reply(activities.get(accounts.requireAccount(cookie).userId()));
    }

    @PostMapping("/{code}/claim")
    ResponseEntity<ActivityRotation.Claim> claim(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                                  @PathVariable String code) {
        return reply(activities.claim(accounts.requireAccount(cookie).userId(), code));
    }

    private static <T> ResponseEntity<T> reply(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
