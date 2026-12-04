
package chess.feature.gamehistory.service;

import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.model.PersistenceState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameHistoryBackupServiceTest {

    private static final String GAME_ID = "game-1";
    private static final String REDIS_KEY = "game:backup:game-1";
    private static final String PAYLOAD = "{\"gameId\":\"game-1\"}";

    private static final Duration BACKUP_TTL = Duration.ofHours(24);
    private static final Duration PERSISTED_TTL = Duration.ofMinutes(30);
    private static final Duration GIVE_UP_TTL = Duration.ofDays(7);

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private JsonMapper jsonMapper;

    @InjectMocks
    private GameHistoryBackupService backupService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(backupService, "backupTtl", BACKUP_TTL);
        ReflectionTestUtils.setField(backupService, "persistedTtl", PERSISTED_TTL);
        ReflectionTestUtils.setField(backupService, "giveUpTtl", GIVE_UP_TTL);
    }

    // ---------------------------------------------------------------------
    // save
    // ---------------------------------------------------------------------

    @Test
    void save_ShouldWritePendingSnapshotAndReturnTrue() {
        GameHistory history = createHistory();

        when(jsonMapper.writeValueAsString(history))
                .thenReturn(PAYLOAD);

        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                ArgumentMatchers.any(Object[].class)
        )).thenAnswer(invocation -> {
            Object[] args = getScriptArguments(invocation);

            assertArrayEquals(
                    new Object[]{
                            "15",
                            PAYLOAD,
                            backupService.getCurrentBootId(),
                            Long.toString(BACKUP_TTL.toMillis()),
                            PersistenceState.PENDING.name(),
                            PersistenceState.PERSISTED.name(),
                            PersistenceState.GIVE_UP.name()
                    },
                    args
            );

            RedisScript<Long> script = invocation.getArgument(0);

            assertTrue(script.getScriptAsString().contains("stateVersion"));
            assertTrue(script.getScriptAsString().contains("persistenceState"));

            return 1L;
        });

        assertTrue(backupService.save(history, 15L));

        verify(jsonMapper).writeValueAsString(history);
        verify(redisTemplate).execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                ArgumentMatchers.any(Object[].class)
        );
    }

    @Test
    void save_ShouldReturnFalseWhenSnapshotWasNotUpdated() {
        GameHistory history = createHistory();

        when(jsonMapper.writeValueAsString(history))
                .thenReturn(PAYLOAD);

        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                ArgumentMatchers.any(Object[].class)
        )).thenReturn(0L);

        assertFalse(backupService.save(history, 10L));
    }

    @Test
    void save_ShouldRejectNegativeStateVersion() {
        assertThrows(
                IllegalArgumentException.class,
                () -> backupService.save(createHistory(), -1L)
        );

        verifyNoInteractions(redisTemplate, jsonMapper);
    }

    // ---------------------------------------------------------------------
    // findBackupGameIds
    // ---------------------------------------------------------------------

    @Test
    void findBackupGameIds_ShouldReturnGameIdsFromRedisKeys() {
        @SuppressWarnings("unchecked")
        Cursor<String> cursor = mock(Cursor.class);

        when(redisTemplate.scan(any(ScanOptions.class)))
                .thenReturn(cursor);

        when(cursor.hasNext()).thenReturn(true, true, false);
        when(cursor.next()).thenReturn(
                "game:backup:game-1",
                "game:backup:game-2"
        );

        List<String> result = backupService.findBackupGameIds();

        assertEquals(List.of("game-1", "game-2"), result);

        verify(redisTemplate).scan(any(ScanOptions.class));
        verify(cursor).close();
    }

    // ---------------------------------------------------------------------
    // findBackup
    // ---------------------------------------------------------------------

    @Test
    void findBackup_ShouldDeserializePendingBackup() {
        GameHistory expected = createHistory();

        Map<Object, Object> entries = new HashMap<>();
        entries.put("persistenceState", PersistenceState.PENDING.name());
        entries.put("payload", PAYLOAD);
        entries.put("bootId", "old-boot");

        mockHashEntries(entries);

        when(jsonMapper.readValue(PAYLOAD, GameHistory.class))
                .thenReturn(expected);

        GameHistoryBackupService.BackupSnapshot result =
                backupService.findBackup(GAME_ID);

        assertNotNull(result);
        assertSame(expected, result.history());
        assertEquals("old-boot", result.bootId());
        assertEquals(PersistenceState.PENDING, result.state());

        verify(jsonMapper).readValue(PAYLOAD, GameHistory.class);
    }

    @Test
    void findBackup_ShouldNotDeserializePersistedBackup() {
        Map<Object, Object> entries = Map.of(
                "persistenceState",
                PersistenceState.PERSISTED.name()
        );

        mockHashEntries(entries);

        GameHistoryBackupService.BackupSnapshot result =
                backupService.findBackup(GAME_ID);

        assertNotNull(result);
        assertNull(result.history());
        assertEquals(PersistenceState.PERSISTED, result.state());

        verifyNoInteractions(jsonMapper);
    }

    @Test
    void findBackup_ShouldNotDeserializeGiveUpBackup() {
        Map<Object, Object> entries = Map.of(
                "persistenceState",
                PersistenceState.GIVE_UP.name()
        );

        mockHashEntries(entries);

        GameHistoryBackupService.BackupSnapshot result =
                backupService.findBackup(GAME_ID);

        assertNotNull(result);
        assertNull(result.history());
        assertEquals(PersistenceState.GIVE_UP, result.state());

        verifyNoInteractions(jsonMapper);
    }

    @Test
    void findBackup_ShouldReturnNullWhenKeyDoesNotExist() {
        mockHashEntries(Map.of());

        assertNull(backupService.findBackup(GAME_ID));

        verifyNoInteractions(jsonMapper);
    }

    // ---------------------------------------------------------------------
    // markPersisted
    // ---------------------------------------------------------------------

    @Test
    void markPersisted_ShouldWriteTombstoneAndUsePersistedTtl() {
        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                ArgumentMatchers.any(Object[].class)
        )).thenAnswer(invocation -> {
            Object[] args = getScriptArguments(invocation);

            assertArrayEquals(
                    new Object[]{
                            PersistenceState.PERSISTED.name(),
                            Long.toString(PERSISTED_TTL.toMillis())
                    },
                    args
            );

            RedisScript<Long> script = invocation.getArgument(0);
            String scriptContent = script.getScriptAsString();

            assertTrue(scriptContent.contains("persistenceState"));
            assertTrue(scriptContent.contains("HDEL"));
            assertTrue(scriptContent.contains("PEXPIRE"));

            return 1L;
        });

        backupService.markPersisted(GAME_ID);

        verify(redisTemplate).execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                ArgumentMatchers.any(Object[].class)
        );
    }

    // ---------------------------------------------------------------------
    // markGiveUp
    // ---------------------------------------------------------------------

    @Test
    void markGiveUp_ShouldKeepBackupAndSetSevenDayTtl() {
        when(redisTemplate.execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                ArgumentMatchers.any(Object[].class)
        )).thenAnswer(invocation -> {
            Object[] args = getScriptArguments(invocation);

            assertEquals(PersistenceState.PERSISTED.name(), args[0]);
            assertEquals(PersistenceState.GIVE_UP.name(), args[1]);
            assertEquals("IllegalArgumentException", args[2]);

            assertDoesNotThrow(
                    () -> Instant.parse(args[3].toString())
            );

            assertEquals(
                    Long.toString(GIVE_UP_TTL.toMillis()),
                    args[4]
            );

            RedisScript<Long> script = invocation.getArgument(0);
            String scriptContent = script.getScriptAsString();

            assertTrue(scriptContent.contains("EXISTS"));
            assertTrue(scriptContent.contains("persistenceState"));
            assertTrue(scriptContent.contains("failureReason"));
            assertTrue(scriptContent.contains("failedAt"));
            assertTrue(scriptContent.contains("PEXPIRE"));

            return 1L;
        });

        backupService.markGiveUp(
                GAME_ID,
                "IllegalArgumentException"
        );

        verify(redisTemplate).execute(
                ArgumentMatchers.<RedisScript<Long>>any(),
                eq(List.of(REDIS_KEY)),
                ArgumentMatchers.any(Object[].class)
        );
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private void mockHashEntries(Map<Object, Object> entries) {
        HashOperations<String, Object, Object> hashOperations =
                mock(HashOperations.class);

        when(redisTemplate.opsForHash())
                .thenReturn(hashOperations);

        when(hashOperations.entries(REDIS_KEY))
                .thenReturn(entries);
    }

    private Object[] getScriptArguments(InvocationOnMock invocation) {
        Object[] rawArgs = invocation.getRawArguments();
        return (Object[]) rawArgs[2];
    }

    private GameHistory createHistory() {
        return GameHistory.builder()
                .gameId(GAME_ID)
                .whitePlayerId("white-player")
                .blackPlayerId("black-player")
                .playerIds(List.of("white-player", "black-player"))
                .moves("e2e4")
                .plyCount(1)
                .build();
    }
}