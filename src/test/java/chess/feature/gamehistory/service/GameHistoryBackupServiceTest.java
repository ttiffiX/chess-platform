package chess.feature.gamehistory.service;

import chess.feature.gamehistory.entity.GameHistory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameHistoryBackupServiceTest {

    private static final String GAME_ID = "game-1";
    private static final String REDIS_KEY = "game:backup:game-1";
    private static final String PAYLOAD = "{\"gameId\":\"game-1\"}";
    private static final Duration BACKUP_TTL = Duration.ofHours(6);

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private JsonMapper jsonMapper;

    @InjectMocks
    private GameHistoryBackupService backupService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(
                backupService,
                "backupTtl",
                BACKUP_TTL
        );
    }

    @Test
    void save_ShouldExecuteScriptAndReturnTrueWhenUpdated() {
        GameHistory history = createHistory();

        when(jsonMapper.writeValueAsString(history))
                .thenReturn(PAYLOAD);

        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                eq("15"),
                eq(PAYLOAD),
                eq("21600000")
        )).thenReturn(1L);

        boolean result = backupService.save(history, 15L);

        assertTrue(result);

        ArgumentCaptor<RedisScript<Long>> scriptCaptor =
                ArgumentCaptor.captor();

        verify(redisTemplate).execute(
                scriptCaptor.capture(),
                eq(List.of(REDIS_KEY)),
                eq("15"),
                eq(PAYLOAD),
                eq("21600000")
        );

        assertTrue(
                scriptCaptor.getValue()
                        .getScriptAsString()
                        .contains("stateVersion")
        );

        verify(jsonMapper).writeValueAsString(history);
    }

    @Test
    void save_ShouldReturnFalseWhenSnapshotIsOutdated() {
        GameHistory history = createHistory();

        when(jsonMapper.writeValueAsString(history))
                .thenReturn(PAYLOAD);

        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                eq("10"),
                eq(PAYLOAD),
                eq("21600000")
        )).thenReturn(0L);

        boolean result = backupService.save(history, 10L);

        assertFalse(result);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findByGameId_ShouldDeserializeStoredPayload() {
        GameHistory expected = createHistory();

        HashOperations<String, Object, Object> hashOperations =
                mock(HashOperations.class);

        when(redisTemplate.opsForHash())
                .thenReturn(hashOperations);

        when(hashOperations.get(REDIS_KEY, "payload"))
                .thenReturn(PAYLOAD);

        when(jsonMapper.readValue(PAYLOAD, GameHistory.class))
                .thenReturn(expected);

        GameHistory result = backupService.findByGameId(GAME_ID);

        assertSame(expected, result);

        verify(hashOperations).get(REDIS_KEY, "payload");
        verify(jsonMapper).readValue(PAYLOAD, GameHistory.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void findByGameId_ShouldReturnNullWhenBackupDoesNotExist() {
        HashOperations<String, Object, Object> hashOperations =
                mock(HashOperations.class);

        when(redisTemplate.opsForHash())
                .thenReturn(hashOperations);

        when(hashOperations.get(REDIS_KEY, "payload"))
                .thenReturn(null);

        assertNull(backupService.findByGameId(GAME_ID));

        verifyNoInteractions(jsonMapper);
    }

    @Test
    void deleteByGameId_ShouldDeleteRedisKey() {
        backupService.deleteByGameId(GAME_ID);

        verify(redisTemplate).delete(REDIS_KEY);
    }

    private GameHistory createHistory() {
        return GameHistory.builder()
                .gameId(GAME_ID)
                .whitePlayerId("white-player")
                .blackPlayerId("black-player")
                .moves("e2e4")
                .plyCount(1)
                .build();
    }
}
