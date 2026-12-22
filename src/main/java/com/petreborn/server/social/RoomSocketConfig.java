package com.petreborn.server.social;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import com.petreborn.server.api.ApiFailure;
import com.petreborn.server.auth.AccountController;
import com.petreborn.server.auth.AccountService;
import jakarta.servlet.http.Cookie;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Configuration
@EnableWebSocket
@Profile("postgres")
class RoomSocketConfig implements WebSocketConfigurer {
    private final RoomSocket socket;
    private final AccountService accounts;
    private final SocialService social;

    RoomSocketConfig(RoomSocket socket, AccountService accounts, SocialService social) {
        this.socket = socket;
        this.accounts = accounts;
        this.social = social;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(socket, "/api/v1/live").addInterceptors(new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler handler, Map<String, Object> attributes) {
                if (!(request instanceof ServletServerHttpRequest http)) {
                    return false;
                }
                var servlet = http.getServletRequest();
                String id = servlet.getParameter("roomId");
                if (id == null) {
                    response.setStatusCode(HttpStatus.BAD_REQUEST);
                    return false;
                }
                Cookie[] cookies = servlet.getCookies();
                String token = cookies == null ? null : Arrays.stream(cookies)
                    .filter(cookie -> AccountController.SESSION_COOKIE.equals(cookie.getName()))
                    .map(Cookie::getValue).findFirst().orElse(null);
                try {
                    var account = accounts.requireAccount(token);
                    String expected = servlet.getParameter("accountId");
                    if (expected != null && !account.userId().toString().equals(expected)) {
                        response.setStatusCode(HttpStatus.CONFLICT);
                        return false;
                    }
                    var room = social.room(account.userId(), UUID.fromString(id));
                    attributes.put(RoomSocket.VISIT, new RoomSocket.Visit(token, account, room));
                    return true;
                } catch (IllegalArgumentException invalidRoom) {
                    response.setStatusCode(HttpStatus.BAD_REQUEST);
                } catch (ApiFailure failure) {
                    response.setStatusCode(failure.status());
                }
                return false;
            }

            @Override
            public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                    WebSocketHandler handler, Exception failure) {
            }
        });
    }
}
