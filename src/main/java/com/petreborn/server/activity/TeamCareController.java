package com.petreborn.server.activity;

import java.util.List;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1/team-care")
class TeamCareController {
    private final AccountService accounts;
    private final TeamCare care;

    TeamCareController(AccountService accounts, TeamCare care) {
        this.accounts = accounts;
        this.care = care;
    }

    @GetMapping
    ResponseEntity<List<TeamCare.View>> get(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie) {
        return reply(care.list(user(cookie)));
    }

    @GetMapping("/invitations")
    ResponseEntity<List<TeamCare.View>> invitations(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie) {
        return reply(care.invitations(user(cookie)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TeamCare.View> invite(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                        @RequestBody Invitation request) {
        return reply(care.invite(user(cookie), request.friendId(), request.requestId(), request.kind()));
    }

    @PutMapping(path = "/{id}/answer", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TeamCare.View> answer(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                         @PathVariable UUID id, @RequestBody Answer request) {
        return reply(care.answer(user(cookie), id, request.accept()));
    }

    @PostMapping("/{id}/claim")
    ResponseEntity<TeamCare.View> claim(@CookieValue(name = AccountController.SESSION_COOKIE, required = false) String cookie,
                                        @PathVariable UUID id) {
        return reply(care.claim(user(cookie), id));
    }

    private UUID user(String cookie) {
        return accounts.requireAccount(cookie).userId();
    }

    private static <T> ResponseEntity<T> reply(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    record Invitation(UUID friendId, UUID requestId, String kind) {
    }

    record Answer(Boolean accept) {
    }
}
