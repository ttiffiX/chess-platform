package chess.feature.gamehistory.service;

import chess.feature.gamehistory.entity.GameHistory;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@RequiredArgsConstructor
@Service
public class GameHistoryBackupService {
    private static final String KEY_PREFIX = "game_history:backup:";

    private final RedisTemplate<String, GameHistory> redisTemplate;

    @Value("${app.game.backup.ttl:12h}")
    private Duration backupTtl;

    public void save(GameHistory history) {
        if (history == null) {
            throw new IllegalArgumentException("Game history must not be null.");
        }

        String key = buildKey(history.getGameId());

        redisTemplate.opsForValue().set(key, history, backupTtl);
    }

    public GameHistory findByGameId(String gameId) {
        return redisTemplate.opsForValue().get(buildKey(gameId));
    }

    public void deleteByGameId(String gameId) {
        redisTemplate.delete(buildKey(gameId));
    }

    private String buildKey(String gameId) {
        if (gameId == null || gameId.isBlank()) {
            throw new IllegalArgumentException("Game ID must not be blank.");
        }

        return KEY_PREFIX + gameId;
    }
}