package com.petreborn.server.social;

import java.util.List;
import java.util.UUID;

import com.petreborn.server.auth.AccountController;
import com.petreborn.server.auth.AccountService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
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
public class SocialController {
    private final AccountService accounts;
    private final SocialService social;
    private final RoomFurniture furniture;
    private final RoomGuestbook guestbook;
    private final RoomRecentVisits recentVisits;
    private final RoomBadges badges;
    private final RoomSettings roomSettings;

    public SocialController(AccountService accounts, SocialService social, RoomFurniture furniture,
                            RoomGuestbook guestbook, RoomRecentVisits recentVisits, RoomBadges badges, RoomSettings roomSettings) {
        this.accounts = accounts;
        this.social = social;
        this.furniture = furniture;
        this.guestbook = guestbook;
        this.recentVisits = recentVisits;
        this.badges = badges;
        this.roomSettings = roomSettings;
    }

    @GetMapping("/friends")
    ResponseEntity<List<SocialService.Friend>> friends(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token) {
        return response(social.friends(accounts.requireAccount(token).userId()));
    }

    @PostMapping(value = "/friends/requests", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SocialService.Friend> request(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @RequestBody FriendRequest request) {
        return response(social.request(accounts.requireAccount(token).userId(), request.username()));
    }

    @PostMapping("/friends/requests/{userId}/accept")
    ResponseEntity<SocialService.Friend> accept(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID userId) {
        return response(social.accept(accounts.requireAccount(token).userId(), userId));
    }

    @GetMapping("/rooms/{roomId}")
    ResponseEntity<SocialService.Room> room(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId) {
        return response(social.room(accounts.requireAccount(token).userId(), roomId));
    }

    @PutMapping(path = "/rooms/{roomId}/settings", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RoomSettings.View> changeRoomSettings(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @RequestBody RoomSettings.Request requested) {
        return response(roomSettings.save(accounts.requireAccount(token).userId(), roomId, requested));
    }

    @GetMapping("/rooms/{roomId}/visits")
    ResponseEntity<List<RoomRecentVisits.Entry>> recentVisits(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token, @PathVariable UUID roomId) {
        return response(recentVisits.list(accounts.requireAccount(token).userId(), roomId));
    }

    @GetMapping("/rooms/{roomId}/badges")
    ResponseEntity<RoomBadges.View> badges(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token, @PathVariable UUID roomId) {
        return response(badges.get(accounts.requireAccount(token).userId(), roomId));
    }

    @PutMapping(path = "/rooms/{roomId}/badges", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RoomBadges.View> selectBadge(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @RequestBody BadgeSelection selection) {
        return response(badges.select(accounts.requireAccount(token).userId(), roomId, selection.code()));
    }

    @GetMapping("/rooms/{roomId}/furniture")
    ResponseEntity<RoomFurniture.Layout> furniture(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId) {
        return response(furniture.get(accounts.requireAccount(token).userId(), roomId));
    }

    @PutMapping(path = "/rooms/{roomId}/furniture", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RoomFurniture.Layout> saveFurniture(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @RequestBody RoomFurniture.Layout layout) {
        return response(furniture.save(accounts.requireAccount(token).userId(), roomId, layout));
    }

    @GetMapping("/rooms/{roomId}/furniture/presets")
    ResponseEntity<List<RoomFurniture.Preset>> furniturePresets(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token, @PathVariable UUID roomId) {
        return response(furniture.presets(accounts.requireAccount(token).userId(), roomId));
    }

    @PutMapping(path = "/rooms/{roomId}/furniture/presets/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RoomFurniture.Preset> saveFurniturePreset(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @PathVariable UUID id, @RequestBody RoomFurniture.PresetRequest preset) {
        return response(furniture.savePreset(accounts.requireAccount(token).userId(), roomId, id, preset));
    }

    @DeleteMapping("/rooms/{roomId}/furniture/presets/{id}")
    ResponseEntity<Void> removeFurniturePreset(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @PathVariable UUID id) {
        furniture.removePreset(accounts.requireAccount(token).userId(), roomId, id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @GetMapping("/rooms/{roomId}/guestbook")
    ResponseEntity<List<RoomGuestbook.Entry>> guestbook(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId) {
        return response(guestbook.list(accounts.requireAccount(token).userId(), roomId));
    }

    @GetMapping("/rooms/{roomId}/guestbook/unread")
    ResponseEntity<RoomGuestbook.Unread> guestbookUnread(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token, @PathVariable UUID roomId) {
        return response(guestbook.unread(accounts.requireAccount(token).userId(), roomId));
    }

    @PutMapping(path = "/rooms/{roomId}/guestbook/read", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RoomGuestbook.Unread> markGuestbookRead(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @RequestBody GuestbookRead request) {
        return response(guestbook.markRead(accounts.requireAccount(token).userId(), roomId, request.throughId()));
    }

    @PostMapping(path = "/rooms/{roomId}/guestbook", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RoomGuestbook.Entry> leaveGuestbookEntry(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @RequestBody GuestbookRequest request) {
        return response(guestbook.add(accounts.requireAccount(token).userId(), roomId, request.requestId(), request.content()));
    }

    @DeleteMapping("/rooms/{roomId}/guestbook/{id}")
    ResponseEntity<Void> removeGuestbookEntry(
            @CookieValue(name = AccountController.SESSION_COOKIE, required = false) String token,
            @PathVariable UUID roomId, @PathVariable UUID id) {
        guestbook.remove(accounts.requireAccount(token).userId(), roomId, id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    record FriendRequest(String username) {
    }

    record GuestbookRequest(UUID requestId, String content) {
    }

    record GuestbookRead(UUID throughId) {
    }

    record BadgeSelection(String code) {
    }
}
