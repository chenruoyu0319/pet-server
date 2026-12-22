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
@RequestMapping("/api/v1/milestones")
class MilestoneController {
    private final AccountService accounts;
    private final MilestoneService milestones;

    MilestoneController(AccountService accounts, MilestoneService milestones) {
        this.accounts = accounts;
        this.milestones = milestones;
    }

    @GetMapping
    ResponseEntity<MilestoneService.View> get(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        var account = accounts.requireAccount(token);
        return reply(milestones.get(account.userId(), account.petId()));
    }

    @PostMapping("/{code}/claim")
    ResponseEntity<MilestoneService.View> claim(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable String code) {
        var account = accounts.requireAccount(token);
        return reply(milestones.claim(account.userId(), account.petId(), code));
    }

    private static ResponseEntity<MilestoneService.View> reply(MilestoneService.View view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
