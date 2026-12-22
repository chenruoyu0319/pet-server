package com.petreborn.server.pet;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.auth.AccountController;
import com.petreborn.server.auth.AccountService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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
@RequestMapping("/api/v1")
public class PetController {
    private final AccountService accounts;
    private final PetService pets;
    private final ReminderPreferences reminders;

    public PetController(AccountService accounts, PetService pets, ReminderPreferences reminders) {
        this.accounts = accounts;
        this.pets = pets;
        this.reminders = reminders;
    }

    @GetMapping("/me/reminders")
    ResponseEntity<Map<String, Boolean>> reminders(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return result(reminders.get(accounts.requireAccount(token).userId()));
    }

    @GetMapping("/me/first-day")
    ResponseEntity<PetService.FirstDay> firstDay(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        var account = accounts.requireAccount(token);
        return result(pets.firstDay(account.userId(), account.petId()));
    }

    @PutMapping(value = "/me/reminders/{kind}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ReminderPreferences.Preference> saveReminder(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable String kind, @RequestBody ReminderPreferences.Preference preference) {
        return result(reminders.save(accounts.requireAccount(token).userId(), kind, preference));
    }

    @GetMapping("/pets/{petId}")
    ResponseEntity<PetService.PetView> getPet(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID petId) {
        return result(pets.getPet(accounts.requireAccount(token).userId(), petId));
    }

    @PostMapping("/pets/{petId}/return")
    ResponseEntity<PetService.ReturnView> reviewReturn(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID petId) {
        return result(pets.reviewReturn(accounts.requireAccount(token).userId(), petId));
    }

    @PostMapping(value = "/pets/{petId}/guest-import", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PetService.PetView> importGuestSave(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID petId, @RequestBody PetService.GuestImport request) {
        return result(pets.importGuestSave(accounts.requireAccount(token).userId(), petId, request));
    }

    @GetMapping("/inventory")
    ResponseEntity<List<PetService.InventoryItem>> inventory(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return result(pets.inventory(accounts.requireAccount(token).userId()));
    }

    @GetMapping("/inventory/favorites")
    ResponseEntity<List<String>> favoriteSupplies(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return result(pets.favoriteSupplies(accounts.requireAccount(token).userId()));
    }

    @PutMapping(value = "/inventory/favorites/{itemCode}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> changeFavorite(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable String itemCode, @RequestBody FavoriteRequest request) {
        UUID player = accounts.requireAccount(token).userId();
        if (request.favorite() == null) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "FAVORITE_REQUIRED", "请指定是否设为常用");
        }
        pets.changeFavorite(player, itemCode, request.favorite());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping(value = "/pets/{petId}/{action:feed|clean|play}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PetService.CareResult> care(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID petId, @PathVariable String action, @RequestBody PetService.CareRequest request) {
        var kind = PetService.Action.valueOf(action.toUpperCase(Locale.ROOT));
        return result(pets.care(accounts.requireAccount(token).userId(), petId, kind, request));
    }

    private static <T> ResponseEntity<T> result(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    record FavoriteRequest(Boolean favorite) {
    }
}
