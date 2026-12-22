package com.petreborn.server.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import com.petreborn.server.api.ApiFailure;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
@Profile("postgres")
public class AccountService {
    static final Duration SESSION_LIFETIME = Duration.ofDays(7);
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9_]{3,32}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final JdbcClient jdbc;
    private final SecureRandom random = new SecureRandom();
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(12);
    private final String dummyHash = passwords.encode("timing-placeholder");

    public AccountService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    Session register(String username, String password, String nickname, String petName, String eggChoice) {
        String normalized = normalize(username);
        if (normalized == null || !validPassword(password)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_CREDENTIALS",
                "用户名需为 3–32 位字母、数字或下划线，密码至少 10 位且最多 72 字节");
        }
        String displayName = nickname == null ? normalized : nickname.trim();
        if (displayName.isEmpty() || displayName.codePointCount(0, displayName.length()) > 64
                || displayName.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_NICKNAME", "昵称需为 1–64 个可显示字符");
        }
        String chosenName = petName == null ? null : petName.strip();
        if ((chosenName != null || eggChoice != null)
            && (chosenName == null || chosenName.isEmpty() || chosenName.codePointCount(0, chosenName.length()) > 16
                || chosenName.codePoints().anyMatch(Character::isISOControl)
                || !("blue".equals(eggChoice) || "violet".equals(eggChoice)))) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_PET_ADOPTION", "请选择企鹅蛋，并给企鹅取一个 1–16 字的昵称");
        }
        Account account = new Account(UUID.randomUUID(), normalized, displayName, UUID.randomUUID(), chosenName, eggChoice);
        try {
            jdbc.sql("INSERT INTO users (id, username, password_hash, nickname) VALUES (?, ?, ?, ?)")
                .params(account.userId(), account.username(), passwords.encode(password), account.nickname()).update();
        } catch (DuplicateKeyException exception) {
            throw new ApiFailure(HttpStatus.CONFLICT, "USERNAME_TAKEN", "该用户名已注册");
        }
        jdbc.sql("""
            INSERT INTO pets (id, owner_user_id, last_settled_at, name, egg_choice)
            VALUES (:id, :owner, :settled, :name, :egg)
            """).param("id", account.petId()).param("owner", account.userId()).param("settled", now())
            .param("name", account.petName(), java.sql.Types.VARCHAR).param("egg", account.eggChoice(), java.sql.Types.VARCHAR).update();
        jdbc.sql("INSERT INTO inventories (user_id, item_code, quantity) VALUES (?, 'food_basic', 10), (?, 'soap_basic', 5), (?, 'pond_fry', 1)")
            .params(account.userId(), account.userId(), account.userId()).update();
        jdbc.sql("INSERT INTO rooms (id, owner_user_id) VALUES (?, ?)")
            .params(account.userId(), account.userId()).update();
        return issue(account);
    }

    @Transactional
    Session login(String username, String password) {
        String normalized = normalize(username);
        if (normalized == null || !validPassword(password)) {
            throw loginFailed();
        }
        var credential = jdbc.sql("""
            SELECT u.id, u.username, u.nickname, p.id AS pet_id, p.name AS pet_name, p.egg_choice, u.password_hash
            FROM users u JOIN pets p ON p.owner_user_id = u.id
            WHERE u.username = ?
            """).param(normalized)
            .query((row, number) -> new Credential(account(row), row.getString("password_hash"))).optional();
        boolean matches = passwords.matches(password, credential.map(Credential::hash).orElse(dummyHash));
        if (!matches || credential.isEmpty()) {
            throw loginFailed();
        }
        return issue(credential.get().account());
    }

    public Account requireAccount(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw loginRequired();
        }
        Account account = jdbc.sql("""
            SELECT u.id, u.username, u.nickname, p.id AS pet_id, p.name AS pet_name, p.egg_choice
            FROM auth_sessions s JOIN users u ON u.id = s.user_id
            JOIN pets p ON p.owner_user_id = u.id
            WHERE s.token_hash = ? AND s.expires_at > ?
            """).params(hash(token), now())
            .query((row, number) -> account(row)).optional().orElseThrow(AccountService::loginRequired);
        String expected = expectedAccount();
        if (expected != null && !account.userId().toString().equals(expected)) {
            throw new ApiFailure(HttpStatus.CONFLICT, "SESSION_ACCOUNT_CHANGED", "浏览器登录的账号已切换，请确认当前账号");
        }
        return account;
    }

    void logout(String token) {
        if (expectedAccount() != null) requireAccount(token);
        if (token != null && TOKEN.matcher(token).matches()) {
            jdbc.sql("DELETE FROM auth_sessions WHERE token_hash = ?").param(hash(token)).update();
        }
    }

    private static String expectedAccount() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
            ? attributes.getRequest().getHeader("X-Pet-Account") : null;
    }

    private Session issue(Account account) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        OffsetDateTime issued = now();
        jdbc.sql("INSERT INTO auth_sessions (token_hash, user_id, created_at, expires_at) VALUES (?, ?, ?, ?)")
            .params(hash(token), account.userId(), issued, issued.plus(SESSION_LIFETIME)).update();
        return new Session(account, token);
    }

    private static Account account(ResultSet row) throws SQLException {
        return new Account(row.getObject("id", UUID.class), row.getString("username"), row.getString("nickname"),
            row.getObject("pet_id", UUID.class), row.getString("pet_name"), row.getString("egg_choice"));
    }

    private static String normalize(String username) {
        String normalized = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        return USERNAME.matcher(normalized).matches() ? normalized : null;
    }

    private static boolean validPassword(String password) {
        return password != null && password.length() >= 10 && password.length() <= 72
            && password.getBytes(StandardCharsets.UTF_8).length <= 72 && password.indexOf(0) < 0;
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Missing SHA-256", exception);
        }
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    private static ApiFailure loginRequired() {
        return new ApiFailure(HttpStatus.UNAUTHORIZED, "LOGIN_REQUIRED", "请先登录");
    }

    private static ApiFailure loginFailed() {
        return new ApiFailure(HttpStatus.UNAUTHORIZED, "LOGIN_FAILED", "用户名或密码不正确");
    }

    public record Account(UUID userId, String username, String nickname, UUID petId, String petName, String eggChoice) {
    }

    record Session(Account account, String token) {
    }

    private record Credential(Account account, String hash) {
    }
}
