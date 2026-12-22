package com.petreborn.server.auth;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
@RequestMapping("/api/v1")
public class AccountController {
    public static final String SESSION_COOKIE = "pet_session";

    private final AccountService accounts;
    private final boolean secureCookie;

    public AccountController(AccountService accounts,
            @Value("${pet.session.secure-cookie:false}") boolean secureCookie) {
        this.accounts = accounts;
        this.secureCookie = secureCookie;
    }

    @PostMapping(value = "/auth/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AccountService.Account> register(@RequestBody Credentials request) {
        return signedIn(HttpStatus.CREATED, accounts.register(request.username(), request.password(), request.nickname(),
            request.petName(), request.eggChoice()));
    }

    @PostMapping(value = "/auth/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<AccountService.Account> login(@RequestBody Credentials request) {
        return signedIn(HttpStatus.OK, accounts.login(request.username(), request.password()));
    }

    @GetMapping("/me")
    ResponseEntity<AccountService.Account> me(@CookieValue(name = SESSION_COOKIE, required = false) String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(accounts.requireAccount(token));
    }

    @PostMapping("/auth/logout")
    ResponseEntity<Void> logout(@CookieValue(name = SESSION_COOKIE, required = false) String token) {
        accounts.logout(token);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).build();
    }

    private ResponseEntity<AccountService.Account> signedIn(HttpStatus status, AccountService.Session session) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
            .header(HttpHeaders.SET_COOKIE, cookie(session.token(), AccountService.SESSION_LIFETIME))
            .body(session.account());
    }

    private String cookie(String token, Duration maxAge) {
        return ResponseCookie.from(SESSION_COOKIE, token).path("/").sameSite("Strict")
            .httpOnly(true).secure(secureCookie).maxAge(maxAge).build().toString();
    }

    record Credentials(String username, String password, String nickname, String petName, String eggChoice) {
    }
}
