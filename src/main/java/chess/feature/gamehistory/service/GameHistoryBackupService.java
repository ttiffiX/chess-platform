package chess.feature.gamehistory.service;

import chess.feature.gamehistory.entity.GameHistory;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class GameHistoryBackupService {

    private static final String BACKUP_HASH_KEY = "game_history:backups";

    private final RedisTemplate<String, GameHistory> redisTemplate;

    public void save(GameHistory history) {
        if (history == null) {
            throw new IllegalArgumentException("Game history must not be null.");
        }

        String gameId = requireGameId(history.getGameId());

        redisTemplate.<String, GameHistory>opsForHash().put(BACKUP_HASH_KEY, gameId, history);
    }

    public GameHistory findByGameId(String gameId) {
        requireGameId(gameId);

        return redisTemplate.<String, GameHistory>opsForHash().get(BACKUP_HASH_KEY, gameId);
    }

    public List<GameHistory> findAll() {
        Map<String, GameHistory> backups =
                redisTemplate.<String, GameHistory>opsForHash().entries(BACKUP_HASH_KEY);

        if (backups.isEmpty()) {
            return List.of();
        }

        return List.copyOf(backups.values());
    }

    public void deleteByGameId(String gameId) {
        requireGameId(gameId);

        redisTemplate.<String, GameHistory>opsForHash().delete(BACKUP_HASH_KEY, gameId);
    }

    private String requireGameId(String gameId) {
        if (gameId == null || gameId.isBlank()) {
            throw new IllegalArgumentException("Game ID must not be blank.");
        }

        return gameId;
    }
}