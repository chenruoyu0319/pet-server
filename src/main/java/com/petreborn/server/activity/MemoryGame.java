package com.petreborn.server.activity;

import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.petreborn.server.api.ApiFailure;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("postgres")
class MemoryGame {
    private static final int CARDS = 12;
    private static final int ALL_MATCHED = (1 << CARDS) - 1;
    private static final long REWARD = 2;
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final String REWARD_KIND = "memory_reward";
    private static final String ROWS = """
        SELECT id, board, matched, first_card, second_card, moves, revision, reward, started_at, completed_at, ended_at
        FROM memory_games WHERE user_id = :user
        """;
    private static final String ACTIVE = " AND completed_at IS NULL AND ended_at IS NULL";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final Wallet wallet;
    private final ObjectMapper json;

    MemoryGame(JdbcClient jdbc, Wallet wallet, ObjectMapper json) {
        this.jdbc = jdbc;
        this.wallet = wallet;
        this.json = json;
    }

    Optional<View> current(UUID owner) {
        return active(owner).or(() -> completed(owner)).map(MemoryGame::view);
    }

    @Transactional
    public View start(UUID owner, UUID requestId) {
        if (requestId == null) throw invalid("请提供游戏编号");
        wallet.lock(owner);
        var existing = find(owner, requestId);
        if (existing.isPresent()) return view(existing.get());
        var active = active(owner);
        if (active.isPresent()) return view(active.get());
        int inserted = jdbc.sql("INSERT INTO memory_games (id, user_id, board) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
            .params(requestId, owner, shuffled()).update();
        if (inserted != 1) throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "游戏编号不可用");
        return view(require(owner, requestId));
    }

    @Transactional
    public View flip(UUID owner, UUID gameId, UUID requestId, Integer card, Integer revision) {
        if (requestId == null || card == null || card < 0 || card >= CARDS || revision == null || revision < 0) {
            throw invalid("翻牌请求不完整");
        }
        wallet.lock(owner);
        Game game = require(owner, gameId);
        var receipt = jdbc.sql("SELECT card, result::text FROM memory_flips WHERE game_id=? AND request_id=?")
            .params(gameId, requestId).query((row, number) -> new Receipt(row.getInt(1), row.getString(2))).optional();
        if (receipt.isPresent()) {
            if (receipt.get().card() != card) throw new ApiFailure(HttpStatus.CONFLICT, "REQUEST_ID_REUSED", "操作编号已用于其他牌");
            return decode(receipt.get().result());
        }
        if (game.completed() != null || game.ended() != null || game.revision() != revision) {
            throw new ApiFailure(HttpStatus.CONFLICT, "MEMORY_CHANGED", "棋局已更新，请读取当前棋局");
        }
        if (matched(game.matched(), card) || Objects.equals(game.first(), card) && game.second() == null) {
            throw invalid("请选择另一张未配对的牌");
        }

        Game next = flipped(game, card);
        if (next.completed() != null) next = award(owner, next);
        write(next);
        View result = view(next);
        jdbc.sql("INSERT INTO memory_flips (game_id, request_id, card, result) VALUES (?, ?, ?, CAST(? AS jsonb))")
            .params(gameId, requestId, card, encode(result)).update();
        return result;
    }

    @Transactional
    public View end(UUID owner, UUID gameId) {
        wallet.lock(owner);
        var game = require(owner, gameId);
        if (game.completed() == null && game.ended() == null) {
            jdbc.sql("UPDATE memory_games SET ended_at=now(), revision=revision+1 WHERE id=?").param(gameId).update();
        }
        return view(require(owner, gameId));
    }

    History history(UUID owner) {
        List<Record> recent = jdbc.sql(ROWS + " AND completed_at IS NOT NULL ORDER BY completed_at DESC, id DESC LIMIT 20")
            .param("user", owner).query((row, index) -> record(map(row))).list();
        Record best = jdbc.sql(ROWS + " AND completed_at IS NOT NULL ORDER BY moves, completed_at-started_at, id LIMIT 1")
            .param("user", owner).query((row, index) -> record(map(row))).optional().orElse(null);
        return new History(best, recent);
    }

    private Game award(UUID owner, Game completed) {
        String date = completed.completed().atZone(SHANGHAI).toLocalDate().toString();
        if (wallet.hasEntry(owner, REWARD_KIND, date)) return completed;
        wallet.change(owner, REWARD_KIND, date, REWARD);
        return new Game(completed.id(), completed.board(), completed.matched(), completed.first(), completed.second(), completed.moves(),
            completed.revision(), REWARD, completed.started(), completed.completed(), null);
    }

    private static Game flipped(Game game, int index) {
        int count = game.moves();
        int matches = game.matched();
        Integer first = game.first();
        Integer second = null;
        if (first == null || game.second() != null) {
            first = index;
        } else {
            count += 1;
            if (game.board().charAt(first) == game.board().charAt(index)) {
                matches |= 1 << first | 1 << index;
                first = null;
            } else {
                second = index;
            }
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant completed = matches == ALL_MATCHED ? (now.isBefore(game.started()) ? game.started() : now) : null;
        return new Game(game.id(), game.board(), matches, first, second, count, game.revision() + 1, game.reward(), game.started(), completed, null);
    }

    private void write(Game next) {
        jdbc.sql("""
            UPDATE memory_games SET matched=:matched, first_card=:first, second_card=:second, moves=:moves,
                revision=:rev, completed_at=:completed, reward=:reward WHERE id=:id
            """).param("matched", next.matched()).param("first", next.first(), Types.INTEGER)
            .param("second", next.second(), Types.INTEGER).param("moves", next.moves())
            .param("rev", next.revision()).param("completed", next.completed() == null ? null : next.completed().atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
            .param("reward", next.reward()).param("id", next.id()).update();
    }

    private Optional<Game> find(UUID owner, UUID id) {
        return jdbc.sql(ROWS + " AND id=:id").param("user", owner).param("id", id).query((row, number) -> map(row)).optional();
    }

    private Game require(UUID owner, UUID id) {
        return find(owner, id).orElseThrow(() -> new ApiFailure(HttpStatus.NOT_FOUND, "MEMORY_NOT_FOUND", "找不到这局配对"));
    }

    private Optional<Game> active(UUID owner) {
        return jdbc.sql(ROWS + ACTIVE).param("user", owner).query((row, number) -> map(row)).optional();
    }

    private Optional<Game> completed(UUID owner) {
        return jdbc.sql(ROWS + " AND completed_at IS NOT NULL ORDER BY completed_at DESC, id DESC LIMIT 1")
            .param("user", owner).query((row, number) -> map(row)).optional();
    }

    private static Game map(ResultSet row) throws SQLException {
        return new Game(row.getObject("id", UUID.class), row.getString("board"), row.getInt("matched"), row.getObject("first_card", Integer.class),
            row.getObject("second_card", Integer.class), row.getInt("moves"), row.getInt("revision"), row.getLong("reward"),
            time(row, "started_at"), time(row, "completed_at"), time(row, "ended_at"));
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String shuffled() {
        char[] cards = "001122334455".toCharArray();
        for (int index = cards.length - 1; index > 0; index--) {
            int other = RANDOM.nextInt(index + 1);
            char chosen = cards[index];
            cards[index] = cards[other];
            cards[other] = chosen;
        }
        return new String(cards);
    }

    private static View view(Game game) {
        var cards = IntStream.range(0, CARDS).mapToObj(index -> {
            boolean matched = matched(game.matched(), index);
            boolean revealed = matched || Objects.equals(game.first(), index) || Objects.equals(game.second(), index);
            return new Card(revealed ? game.board().charAt(index) - '0' : null, matched);
        }).toList();
        String status = game.completed() != null ? "completed" : game.ended() != null ? "ended" : "playing";
        return new View(game.id(), status, game.revision(), game.moves(), cards, game.reward(),
            game.completed() == null ? null : Duration.between(game.started(), game.completed()).toMillis());
    }

    private static Record record(Game game) {
        return new Record(game.id(), game.moves(), Duration.between(game.started(), game.completed()).toMillis(), game.completed(), game.reward());
    }

    private static boolean matched(int mask, int index) {
        return (mask & 1 << index) != 0;
    }

    private static ApiFailure invalid(String message) {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_MEMORY_ACTION", message);
    }

    private String encode(View view) {
        try { return json.writeValueAsString(view); }
        catch (JsonProcessingException error) { throw new IllegalStateException("Cannot store memory result", error); }
    }

    private View decode(String stored) {
        try { return json.readValue(stored, View.class); }
        catch (JsonProcessingException error) { throw new IllegalStateException("Cannot read memory result", error); }
    }

    private record Receipt(int card, String result) {
    }

    private record Game(UUID id, String board, int matched, Integer first, Integer second, int moves, int revision,
                        long reward, Instant started, Instant completed, Instant ended) {
    }

    record Card(Integer symbol, boolean matched) {
    }

    record View(UUID id, String status, int revision, int moves, List<Card> cards, long reward, Long elapsedMs) {
    }

    record Record(UUID id, int moves, long elapsedMs, Instant completedAt, long reward) {
    }

    record History(Record best, List<Record> recent) {
    }
}
