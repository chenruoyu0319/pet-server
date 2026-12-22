package com.petreborn.server.activity;

import com.petreborn.server.auth.AccountController;
import com.petreborn.server.auth.AccountService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("postgres")
class WalletHistoryController {
    private final AccountService accounts;
    private final WalletHistory wallet;

    WalletHistoryController(AccountService accounts, WalletHistory wallet) {
        this.accounts = accounts;
        this.wallet = wallet;
    }

    @GetMapping("/api/v1/wallet/history")
    ResponseEntity<WalletHistory.Page> history(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @RequestParam(required = false) String before) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(wallet.get(accounts.requireAccount(token).userId(), before));
    }
}
