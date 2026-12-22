package com.petreborn.server.activity;

import java.time.Instant;
import java.time.LocalDate;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1")
public class ActivityController {
    private final AccountService accounts;
    private final ActivityService activities;

    public ActivityController(AccountService accounts, ActivityService activities) {
        this.accounts = accounts;
        this.activities = activities;
    }

    @GetMapping("/activities")
    ResponseEntity<ActivityService.View> get(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return reply(activities.get(accounts.requireAccount(token).userId(), false));
    }

    @GetMapping("/travel-journal")
    ResponseEntity<ActivityService.TravelJournal> travelJournal(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @RequestParam(required = false) UUID before, @RequestParam(required = false) String destination,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate through) {
        return reply(activities.travelJournal(accounts.requireAccount(token).userId(), before, destination, from, through));
    }

    @PostMapping(path = "/activities", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ActivityService.View> start(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @RequestBody StartRequest request) {
        UUID userId = accounts.requireAccount(token).userId();
        return reply(activities.start(userId, request.requestId(), ActivityService.Kind.parse(request.kind()),
            request.destination(), request.program(), false));
    }

    @PostMapping("/activities/{id}/claim")
    ResponseEntity<ActivityService.View> claim(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID id) {
        return reply(activities.claim(accounts.requireAccount(token).userId(), id, false));
    }

    @GetMapping("/work")
    ResponseEntity<WorkView> getWork(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return reply(WorkView.from(activities.get(accounts.requireAccount(token).userId(), true)));
    }

    @PostMapping(path = "/work", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<WorkView> startWork(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @RequestBody StartRequest request) {
        return reply(WorkView.from(activities.start(accounts.requireAccount(token).userId(), request.requestId(),
            ActivityService.Kind.WORK, null, null, true)));
    }

    @PostMapping("/work/{id}/claim")
    ResponseEntity<WorkView> claimWork(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID id) {
        return reply(WorkView.from(activities.claim(accounts.requireAccount(token).userId(), id, true)));
    }

    private static <T> ResponseEntity<T> reply(T view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }

    record StartRequest(UUID requestId, String kind, String destination, String program) {
    }

    record WorkView(long balance, String status, WorkRun run, Instant serverTime) {
        static WorkView from(ActivityService.View view) {
            var run = view.run();
            var work = run == null ? null : new WorkRun(run.id(), run.startedAt(), run.finishesAt(), run.reward(), run.claimedAt());
            return new WorkView(view.balance(), view.status(), work, view.serverTime());
        }
    }

    record WorkRun(UUID id, Instant startedAt, Instant finishesAt, long reward, Instant claimedAt) {
    }
}
