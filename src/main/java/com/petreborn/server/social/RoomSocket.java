package com.petreborn.server.social;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.auth.AccountService;
import com.petreborn.server.pet.PetCareEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
@Profile("postgres")
class RoomSocket extends TextWebSocketHandler {
    static final String VISIT = "roomVisit";
    private static final CloseStatus VISITS_CLOSED = new CloseStatus(4003, "Room closed to visitors");

    private final AccountService accounts;
    private final SocialService social;
    private final RoomChat chat;
    private final RoomFurniture furniture;
    private final RoomRecentVisits recentVisits;
    private final ObjectMapper json;
    private final Map<String, Connection> connections = new HashMap<>();

    RoomSocket(AccountService accounts, SocialService social, RoomChat chat, RoomFurniture furniture,
               RoomRecentVisits recentVisits, ObjectMapper json) {
        this.accounts = accounts;
        this.social = social;
        this.chat = chat;
        this.furniture = furniture;
        this.recentVisits = recentVisits;
        this.json = json;
    }

    @Override
    public synchronized void afterConnectionEstablished(WebSocketSession session) {
        Visit visit = (Visit) session.getAttributes().get(VISIT);
        session.setTextMessageSizeLimit(4096);
        var connection = new Connection(new ConcurrentWebSocketSessionDecorator(session, 5000, 65536), visit);
        UUID roomId = visit.room().roomId();
        SocialService.Room latest;
        try {
            latest = social.room(visit.account().userId(), roomId);
        } catch (ApiFailure failure) {
            close(session, VISITS_CLOSED);
            return;
        }
        recentVisits.record(visit.room(), visit.account().userId());
        var messages = chat.history(roomId);
        connections.put(session.getId(), connection);
        send(connection, event("room.snapshot", roomId, null,
            new Snapshot(latest, members(roomId), messages, furniture.snapshot(roomId))));
        announcePresence(roomId);
    }

    @Override
    protected synchronized void handleTextMessage(WebSocketSession session, TextMessage message) {
        Connection connection = connections.get(session.getId());
        if (connection == null) {
            return;
        }
        Visit visit = connection.visit();
        UUID roomId = visit.room().roomId();
        UUID userId = visit.account().userId();
        try {
            accounts.requireAccount(visit.token());
            social.room(userId, roomId);
        } catch (ApiFailure failure) {
            close(connection.socket(), CloseStatus.POLICY_VIOLATION);
            return;
        }

        String command;
        String content;
        try {
            var data = json.readTree(message.getPayload());
            command = data == null ? "" : data.path("type").asText();
            content = data == null ? "" : data.path("content").asText("").strip();
        } catch (JsonProcessingException invalidJson) {
            error(connection, "INVALID_MESSAGE");
            return;
        }
        if ("ping".equals(command)) {
            send(connection, event("pong", roomId, null, Map.of()));
        } else if ("chat.send".equals(command) && !content.isEmpty()
                && content.codePointCount(0, content.length()) <= 280
                && content.codePoints().noneMatch(Character::isISOControl)) {
            try {
                var saved = chat.add(roomId, userId, visit.account().nickname(), content);
                publish(roomId, event("chat.message_created", roomId, userId, saved));
            } catch (ApiFailure failure) {
                close(connection.socket(), VISITS_CLOSED);
            }
        } else {
            error(connection, "INVALID_MESSAGE");
        }
    }

    @Override
    public synchronized void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Connection removed = connections.remove(session.getId());
        if (removed != null) {
            announcePresence(removed.visit().room().roomId());
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        close(session, CloseStatus.SERVER_ERROR);
    }

    @TransactionalEventListener
    public synchronized void onCare(PetCareEvent care) {
        var rooms = connections.values().stream()
            .filter(connection -> connection.visit().room().ownerId().equals(care.ownerId())
                || connection.visit().account().userId().equals(care.ownerId()))
            .map(connection -> connection.visit().room().roomId()).distinct().toList();
        for (UUID room : rooms) {
            publish(room, event("room.pet_action", room, care.ownerId(),
                Map.of("petId", care.petId(), "action", care.action())));
        }
    }

    @TransactionalEventListener
    public synchronized void onFurnitureChanged(RoomFurniture.Changed change) {
        publish(change.roomId(), event("room.furniture_changed", change.roomId(), change.ownerId(), change.layout()));
    }

    @TransactionalEventListener
    public synchronized void onSettingsChanged(RoomSettings.Changed change) {
        RoomSettings.View latest = social.room(change.ownerId(), change.roomId()).settings();
        if (latest.revision() != change.settings().revision()) return;
        if (!latest.visitsOpen()) {
            var visitors = connections.entrySet().stream().filter(entry -> inRoom(entry.getValue(), change.roomId())
                && !entry.getValue().visit().account().userId().equals(change.ownerId())).map(Map.Entry::getKey).toList();
            visitors.forEach(id -> close(connections.remove(id).socket(), VISITS_CLOSED));
            if (!visitors.isEmpty()) announcePresence(change.roomId());
        }
        publish(change.roomId(), event("room.settings_changed", change.roomId(), change.ownerId(), latest));
    }

    @TransactionalEventListener
    public synchronized void onGuestbookChanged(RoomGuestbook.Changed change) {
        var update = event("room.guestbook_changed", change.roomId(), null, Map.of());
        var owners = connections.values().stream().filter(connection -> connection.visit().account().userId().equals(change.ownerId())).toList();
        owners.forEach(connection -> send(connection, update));
    }

    @TransactionalEventListener
    public synchronized void onFriendshipChanged(SocialService.FriendshipChanged change) {
        notifyParticipants(change.first(), change.second(), "friends.changed");
    }

    @TransactionalEventListener
    public synchronized void onCooperationChanged(SocialService.CooperationChanged change) {
        notifyParticipants(change.first(), change.second(), "team-care.changed");
    }

    private void notifyParticipants(UUID first, UUID second, String type) {
        for (var connection : List.copyOf(connections.values())) {
            UUID account = connection.visit().account().userId();
            if (account.equals(first) || account.equals(second)) {
                send(connection, event(type, connection.visit().room().roomId(), null, Map.of()));
            }
        }
    }

    @TransactionalEventListener
    public synchronized void onBadgeChanged(RoomBadges.Changed change) {
        publish(change.roomId(), event("room.badge_changed", change.roomId(), null, change));
    }

    private void announcePresence(UUID roomId) {
        publish(roomId, event("room.member_presence_changed", roomId, null, Map.of("members", members(roomId))));
    }

    private List<Member> members(UUID roomId) {
        return connections.values().stream().filter(connection -> inRoom(connection, roomId))
            .map(connection -> connection.visit().account())
            .map(account -> new Member(account.userId(), account.nickname(), account.petId()))
            .distinct().toList();
    }

    private static boolean inRoom(Connection connection, UUID roomId) {
        return connection.visit().room().roomId().equals(roomId);
    }

    private void publish(UUID roomId, Event event) {
        var recipients = connections.values().stream().filter(connection -> inRoom(connection, roomId)).toList();
        for (Connection recipient : recipients) {
            send(recipient, event);
        }
    }

    private void send(Connection connection, Event event) {
        try {
            connection.socket().sendMessage(new TextMessage(json.writeValueAsString(event)));
        } catch (IOException | IllegalStateException failure) {
            close(connection.socket(), CloseStatus.SERVER_ERROR);
        }
    }

    private void error(Connection connection, String code) {
        send(connection, event("error", connection.visit().room().roomId(), null, Map.of("code", code)));
    }

    private static void close(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException ignored) {
            // A disconnected transport is already closing.
        }
    }

    private static Event event(String type, UUID roomId, UUID senderId, Object payload) {
        return new Event(1, type, UUID.randomUUID(), roomId, senderId, Instant.now(), payload);
    }

    record Visit(String token, AccountService.Account account, SocialService.Room room) {
    }

    private record Connection(WebSocketSession socket, Visit visit) {
    }

    private record Member(UUID userId, String nickname, UUID petId) {
    }

    private record Snapshot(SocialService.Room room, List<Member> members, List<RoomChat.Message> messages,
                            RoomFurniture.Layout furniture) {
    }

    private record Event(int version, String type, UUID eventId, UUID roomId, UUID senderId,
                         Instant occurredAt, Object payload) {
    }
}
