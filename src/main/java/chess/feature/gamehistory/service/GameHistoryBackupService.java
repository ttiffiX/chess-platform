package chess.feature.gamehistory.service;

import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.model.PersistenceState;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@RequiredArgsConstructor
@Service
public class GameHistoryBackupService {

    private static final String KEY_PREFIX = "game:backup:";
    private static final String PAYLOAD_FIELD = "payload";
    private static final String BOOT_ID_FIELD = "bootId";
    private static final String PERSISTENCE_STATE_FIELD = "persistenceState";

    private final StringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;

    @Value("${app.game.backup.ttl:24h}")
    private Duration backupTtl;

    @Value("${app.game.backup.persisted-ttl:30m}")
    private Duration persistedTtl;

    @Value("${app.game.backup.give-up-ttl:7d}")
    private Duration giveUpTtl;

    // UUID mới cho mỗi lần BE khởi động.
    @Getter
    private final String currentBootId = UUID.randomUUID().toString();

    private static final DefaultRedisScript<Long> SAVE_SCRIPT =
            new DefaultRedisScript<>("""
                    local state = redis.call('HGET', KEYS[1], 'persistenceState')

                    if state == ARGV[6] or state == ARGV[7] then
                        return 0
                    end
                    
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
                            'payload', ARGV[2],
                            'bootId', ARGV[3],
                            'persistenceState', ARGV[5]
                        )
                    
                        redis.call(
                            'HDEL',
                            KEYS[1],
                            'failureReason',
                            'failedAt'
                        )

                        redis.call('PEXPIRE', KEYS[1], ARGV[4])
                        return 1
                    end
                    
                    return 0
                    """, Long.class);

    private static final DefaultRedisScript<Long> MARK_PERSISTED_SCRIPT =
            new DefaultRedisScript<>("""
                    redis.call(
                        'HSET',
                        KEYS[1],
                        'persistenceState',
                        ARGV[1]
                    )

                    redis.call(
                        'HDEL',
                        KEYS[1],
                        'payload',
                        'stateVersion',
                        'bootId',
                        'failureReason',
                        'failedAt'
                    )

                    redis.call('PEXPIRE', KEYS[1], ARGV[2])
                    return 1
                    """, Long.class);

    private static final DefaultRedisScript<Long> MARK_GIVE_UP_SCRIPT =
            new DefaultRedisScript<>("""
                    if redis.call('EXISTS', KEYS[1]) == 0 then
                        return 0
                    end

                    local state = redis.call('HGET', KEYS[1], 'persistenceState')

                    if state == ARGV[1] or state == ARGV[2] then
                        return 0
                    end

                    redis.call(
                        'HSET',
                        KEYS[1],
                        'persistenceState', ARGV[2],
                        'failureReason', ARGV[3],
                        'failedAt', ARGV[4]
                    )

                    redis.call('PEXPIRE', KEYS[1], ARGV[5])
                    return 1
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
                SAVE_SCRIPT,
                List.of(buildKey(history.getGameId())),
                Long.toString(stateVersion),
                jsonMapper.writeValueAsString(history),
                currentBootId,
                Long.toString(ttlMillis),
                PersistenceState.PENDING.name(),
                PersistenceState.PERSISTED.name(),
                PersistenceState.GIVE_UP.name()
        );

        return Long.valueOf(1L).equals(result);
    }

    public List<String> findBackupGameIds() {
        Set<String> gameIds = new LinkedHashSet<>();

        ScanOptions options = ScanOptions.scanOptions()
                .match(KEY_PREFIX + "*")
                .count(100)
                .build();

        try (Cursor<String> cursor = redisTemplate.scan(options)) {
            while (cursor.hasNext()) {
                String key = cursor.next();

                if (key.startsWith(KEY_PREFIX)) {
                    gameIds.add(key.substring(KEY_PREFIX.length()));
                }
            }
        }

        return new ArrayList<>(gameIds);
    }

    public BackupSnapshot findBackup(String gameId) {
        Map<Object, Object> entries = redisTemplate.opsForHash()
                .entries(buildKey(gameId));

        if (entries.isEmpty()) {
            return null;
        }

        String stateValue = Objects.toString(
                entries.get(PERSISTENCE_STATE_FIELD),
                PersistenceState.PENDING.name()
        );

        PersistenceState state =
                PersistenceState.valueOf(stateValue);

        String bootId = Objects.toString(
                entries.get(BOOT_ID_FIELD),
                null
        );

        Object payload = entries.get(PAYLOAD_FIELD);
        if (state != PersistenceState.PENDING || payload == null) {
            return new BackupSnapshot(null, bootId, state);
        }

        try {
            GameHistory history = jsonMapper.readValue(
                    payload.toString(),
                    GameHistory.class
            );

            return new BackupSnapshot(history, bootId, state);

        } catch (JacksonException e) {
            throw new IllegalStateException(
                    "Failed to deserialize game history backup: " + gameId,
                    e
            );
        }
    }

    /**
     * Mongo đã lưu thành công:
     * Xóa payload và giữ tombstone để chặn snapshot async cũ.
     */
    public void markPersisted(String gameId) {
        redisTemplate.execute(
                MARK_PERSISTED_SCRIPT,
                List.of(buildKey(gameId)),
                PersistenceState.PERSISTED.name(),
                Long.toString(persistedTtl.toMillis())
        );
    }

    /**
     * Đã give up:
     * Giữ payload để có thể khôi phục thủ công sau này.
     */
    public void markGiveUp(String gameId, String reason) {
        redisTemplate.execute(
                MARK_GIVE_UP_SCRIPT,
                List.of(buildKey(gameId)),
                PersistenceState.PERSISTED.name(),
                PersistenceState.GIVE_UP.name(),
                reason,
                Instant.now().toString(),
                Long.toString(giveUpTtl.toMillis())
        );
    }

    private String buildKey(String gameId) {
        if (gameId == null || gameId.isBlank()) {
            throw new IllegalArgumentException("Game ID must not be blank.");
        }

        return KEY_PREFIX + gameId;
    }

    public record BackupSnapshot(
            GameHistory history,
            String bootId,
            PersistenceState state
    ) {
    }
}