package chess.feature.gamehistory.service;

import chess.feature.gamehistory.entity.GameHistory;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

@RequiredArgsConstructor
@Service
public class GameHistoryBackupService {

    private static final String KEY_PREFIX = "game:backup:";
    private static final String PAYLOAD_FIELD = "payload";

    private final StringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;

    @Value("${app.game.backup.ttl:12h}")
    private Duration backupTtl;

    /**
     * Chỉ cập nhật nếu stateVersion mới lớn hơn version đang lưu.
     * <p>
     * So sánh chuỗi số thập phân để tránh sai số của Lua tonumber()
     * khi stateVersion vượt quá giới hạn số nguyên chính xác của double.
     */
    private static final DefaultRedisScript<Long> SAVE_IF_NEWER_SCRIPT =
            new DefaultRedisScript<>("""
                    local current = redis.call('HGET', KEYS[1], 'stateVersion')
                    local incoming = ARGV[1]
                    
                    local is_newer = false
                    
                    if not current then
                        is_newer = true
                    elseif string.len(incoming) > string.len(current) then
                        is_newer = true
                    elseif string.len(incoming) == string.len(current)
                            and incoming > current then
                        is_newer = true
                    end
                    
                    if is_newer then
                        redis.call(
                            'HSET',
                            KEYS[1],
                            'stateVersion', incoming,
                            'payload', ARGV[2]
                        )
                        redis.call('PEXPIRE', KEYS[1], ARGV[3])
                        return 1
                    end
                    
                    return 0
                    """, Long.class);


    public boolean save(GameHistory history, long stateVersion) {
        if (history == null) {
            throw new IllegalArgumentException("Game history must not be null.");
        }

        if (stateVersion < 0) {
            throw new IllegalArgumentException("State version must not be negative.");
        }

        long ttlMillis = backupTtl.toMillis();
        if (ttlMillis <= 0) {
            throw new IllegalStateException("Backup TTL must be positive.");
        }

        Long result = redisTemplate.execute(
                SAVE_IF_NEWER_SCRIPT,
                List.of(buildKey(history.getGameId())),
                Long.toString(stateVersion),
                jsonMapper.writeValueAsString(history),
                Long.toString(ttlMillis)
        );

        return Long.valueOf(1L).equals(result);
    }

    public GameHistory findByGameId(String gameId) {
        Object value = redisTemplate.opsForHash()
                .get(buildKey(gameId), PAYLOAD_FIELD);

        if (value == null) {
            return null;
        }

        try {
            return jsonMapper.readValue(value.toString(), GameHistory.class);
        } catch (JacksonException e) {
            throw new IllegalStateException(
                    "Failed to deserialize game history backup: " + gameId,
                    e
            );
        }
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