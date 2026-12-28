
package chess.feature.gamehistory.service;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.config.GameHistoryCircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.model.RetryContext;
import com.mongodb.MongoNotPrimaryException;
import com.mongodb.MongoServerUnavailableException;
import com.mongodb.ServerAddress;
import org.bson.BsonDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.convert.ConversionFailedException;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.data.mapping.MappingException;
import org.springframework.data.mongodb.UncategorizedMongoDbException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameHistoryPersisterTest {

    private static final long VERSION = 7L;

    @Mock
    private GameHistoryService historyService;

    @Mock
    private GameHistoryBackupService backupService;

    private GameHistoryPersister persister;

    private CircuitBreaker circuitBreaker;

    @Mock
    private RedisAvailabilityLogger redisAvailabilityLogger;

    @BeforeEach
    void setUp() {
        circuitBreaker = new GameHistoryCircuitBreakerConfig()
                .gameHistoryCircuitBreaker(Duration.ofSeconds(30));

        persister = new GameHistoryPersister(
                historyService,
                backupService,
                redisAvailabilityLogger,
                circuitBreaker
        );
    }

    @Test
    void circuitOpen_ShouldHandOverToRedisWithoutCallingMongo() {
        GameHistory history = createHistory();
        circuitBreaker.transitionToOpenState();

        persister.submit(history, VERSION);

        assertReleased(history);
        verify(backupService).save(history, VERSION);
        verify(historyService, never()).saveGameHistory(any());
        verify(backupService, never()).markGiveUp(anyString(), anyString());
    }

    @Test
    void circuitOpen_ShouldKeepInMemoryWithoutCountingAttemptWhileRedisIsUnavailable() {
        GameHistory history = createHistory();
        circuitBreaker.transitionToOpenState();
        when(backupService.save(history, VERSION))
                .thenThrow(new RedisConnectionFailureException("Redis unavailable"))
                .thenReturn(true);

        persister.submit(history, VERSION);

        assertKeptInMemory(history);
        assertEquals(0, retryMap().get(history.getGameId()).attempts());

        runRetries(1);

        assertReleased(history);
        verify(historyService, never()).saveGameHistory(any());
    }

    @Test
    void circuitOpen_ShouldReleaseRecoveredGameWithoutRewritingBackup() {
        GameHistory history = createHistory();
        circuitBreaker.transitionToOpenState();

        persister.submitRecovered(history);

        assertReleased(history);
        verify(backupService, never()).save(any(), anyLong());
        verify(historyService, never()).saveGameHistory(any());
    }

    @AfterEach
    void tearDown() {
        persister.shutdown();
    }

    @Test
    void submit_ShouldSaveHistoryAndMarkPersisted() {
        GameHistory history = createHistory();

        persister.submit(history, VERSION);

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            verify(historyService).saveGameHistory(history);
            verify(backupService).markPersisted(history.getGameId());

            assertFalse(isPending(history.getGameId()));
            assertEquals(0, persister.pendingCount());
        });
    }

    @Test
    void submit_ShouldIgnoreDuplicateWhileTaskIsRunning() throws Exception {
        GameHistory history = createHistory();

        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch allowTaskToFinish = new CountDownLatch(1);

        doAnswer(_ -> {
            taskStarted.countDown();

            assertTrue(
                    allowTaskToFinish.await(3, TimeUnit.SECONDS),
                    "Task was not released in time"
            );

            return null;
        }).when(historyService).saveGameHistory(history);

        try {
            persister.submit(history, VERSION);

            assertTrue(taskStarted.await(3, TimeUnit.SECONDS));

            // Submit lần thứ hai khi task đầu tiên vẫn đang chạy.
            persister.submit(history, VERSION);

        } finally {
            allowTaskToFinish.countDown();
        }

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            verify(historyService, times(1)).saveGameHistory(history);
            verify(backupService).markPersisted(history.getGameId());

            assertFalse(isPending(history.getGameId()));
        });
    }

    @Test
    void submit_ShouldRetryTransientFailureAndEventuallySucceed() {
        GameHistory history = createHistory();

        AtomicInteger attempts = new AtomicInteger();

        doAnswer(_ -> {
            if (attempts.incrementAndGet() == 1) {
                throw new RuntimeException("Temporary MongoDB failure");
            }

            return null;
        }).when(historyService).saveGameHistory(history);

        persister.submit(history, VERSION);

        // Chủ động chạy lần retry, không cần Spring Scheduler.
        runRetries(1);

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            verify(backupService).markPersisted(history.getGameId());

            assertEquals(0, persister.pendingCount());
            assertFalse(isPending(history.getGameId()));
        });

        verify(historyService, times(2)).saveGameHistory(history);
    }

    @ParameterizedTest
    @MethodSource("permanentErrors")
    void submit_ShouldGiveUpImmediatelyOnPermanentError(RuntimeException error) {
        GameHistory history = createHistory();
        doThrow(error).when(historyService).saveGameHistory(history);

        persister.submit(history, VERSION);

        assertReleased(history);

        // Payload phải nằm trên Redis trước khi đánh dấu GIVE_UP.
        InOrder order = inOrder(backupService);
        order.verify(backupService).save(history, VERSION);
        order.verify(backupService).markGiveUp(history.getGameId(), error.getClass().getSimpleName());

        verify(historyService).saveGameHistory(history);
        verify(backupService, never()).markPersisted(anyString());
    }

    @Test
    void submit_ShouldNotGiveUpWhileRedisIsUnavailable() {
        GameHistory history = createHistory();
        doThrow(new IllegalArgumentException("Invalid history"))
                .when(historyService).saveGameHistory(history);
        doThrow(new RedisConnectionFailureException("Redis unavailable"))
                .when(backupService).save(history, VERSION);

        persister.submit(history, VERSION);

        assertKeptInMemory(history);
        verify(backupService, never()).markGiveUp(anyString(), anyString());
    }

    @Test
    void submit_ShouldReleasePendingIdWhenGiveUpMarkerFails() {
        GameHistory history = createHistory();

        doThrow(new IllegalArgumentException("Invalid history"))
                .when(historyService).saveGameHistory(history);

        doThrow(new RedisConnectionFailureException("Redis unavailable"))
                .when(backupService)
                .markGiveUp(
                        history.getGameId(),
                        "IllegalArgumentException"
                );

        persister.submit(history, VERSION);

        // Đảm bảo lần đầu đã give up và pending ID được giải phóng.
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            verify(backupService).markGiveUp(
                    history.getGameId(),
                    "IllegalArgumentException"
            );

            assertFalse(isPending(history.getGameId()));
            assertEquals(0, persister.pendingCount());
        });

        // Có thể submit lại vì pending ID đã được giải phóng.
        persister.submit(history, VERSION);

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
                verify(historyService, times(2))
                        .saveGameHistory(history)
        );
    }

    @Test
    void submit_ShouldReportRedisUnavailableWhenMarkPersistedFails() {
        GameHistory history = createHistory();

        doThrow(new RedisConnectionFailureException("Redis unavailable"))
                .when(backupService)
                .markPersisted(history.getGameId());

        persister.submit(history, VERSION);

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            verify(historyService, times(1))
                    .saveGameHistory(history);

            verify(redisAvailabilityLogger).onUnavailable(
                    eq("game-history-persister"),
                    any(RedisConnectionFailureException.class)
            );

            assertEquals(0, persister.pendingCount());
            assertFalse(isPending(history.getGameId()));
        });
    }


    @ParameterizedTest
    @MethodSource("infrastructureErrors")
    void retry_ShouldLeaveInfrastructureErrorToRedisRecovery(RuntimeException error) {
        GameHistory history = createHistory();
        doThrow(error).when(historyService).saveGameHistory(history);

        persister.submit(history, VERSION);
        runRetries(2);

        assertReleased(history);
        verify(historyService, times(3)).saveGameHistory(history);
        verify(backupService).save(history, VERSION);
        verify(backupService, never()).markGiveUp(anyString(), anyString());
    }

    @Test
    void retry_ShouldGiveUpOnUnknownErrorAfterMaxAttempts() {
        GameHistory history = createHistory();
        doThrow(new IllegalStateException("Unexpected"))
                .when(historyService).saveGameHistory(history);

        persister.submit(history, VERSION);
        runRetries(2);

        assertReleased(history);
        verify(historyService, times(3)).saveGameHistory(history);
        verify(backupService).markGiveUp(history.getGameId(), "IllegalStateException");
    }

    @Test
    void retry_ShouldKeepInMemoryUntilRedisAcceptsFinalState() {
        GameHistory history = createHistory();
        failWithMongoDown(history);
        when(backupService.save(history, VERSION))
                .thenThrow(new RedisConnectionFailureException("Redis unavailable"))
                .thenReturn(true);

        persister.submit(history, VERSION);
        runRetries(2);

        // Redis lỗi: hết lượt vẫn giữ trong RAM.
        assertKeptInMemory(history);

        // Redis sống lại: ghi bù rồi mới bỏ khỏi RAM.
        runRetries(1);

        assertReleased(history);
        verify(backupService, times(2)).save(history, VERSION);
        verify(backupService, never()).markGiveUp(anyString(), anyString());
    }

    @Test
    void retry_ShouldNotRewriteRecoveredBackup() {
        GameHistory history = createHistory();
        failWithMongoDown(history);

        persister.submitRecovered(history);
        runRetries(2);

        assertReleased(history);
        verify(backupService, never()).save(any(), anyLong());
        verify(backupService, never()).markGiveUp(anyString(), anyString());
    }

    private static Stream<RuntimeException> permanentErrors() {
        return Stream.of(
                new IllegalArgumentException("Invalid history"),
                new MappingException("Cannot map"),
                new ConversionFailedException(
                        TypeDescriptor.valueOf(String.class),
                        TypeDescriptor.valueOf(Integer.class),
                        "x",
                        new NumberFormatException()),
                new DuplicateKeyException("Duplicate")
        );
    }

    private static Stream<RuntimeException> infrastructureErrors() {
        return Stream.of(
                new DataAccessResourceFailureException("MongoDB down"),
                new PermissionDeniedDataAccessException("Wrong credentials", null),
                new MongoNotPrimaryException(new BsonDocument(), new ServerAddress()),
                // Spring bọc lỗi driver không dịch được: phải nhìn vào cause.
                new UncategorizedMongoDbException("Wrapped", new MongoServerUnavailableException("Unavailable"))
        );
    }

    private void failWithMongoDown(GameHistory history) {
        doThrow(new DataAccessResourceFailureException("MongoDB down"))
                .when(historyService).saveGameHistory(history);
    }

    /**
     * Chạy lần lượt từng lần retry, coi như backoff đã hết.
     */
    private void runRetries(int times) {
        for (int i = 0; i < times; i++) {
            await().atMost(Duration.ofSeconds(3))
                    .until(() -> persister.pendingCount() == 1);

            retryMap().replaceAll((_, context) -> new RetryContext(
                    context.gameHistory(),
                    context.stateVersion(),
                    context.attempts(),
                    Instant.EPOCH));
            persister.retryDue();
        }
    }

    private void assertReleased(GameHistory history) {
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertFalse(isPending(history.getGameId()));
            assertEquals(0, persister.pendingCount());
        });
    }

    private void assertKeptInMemory(GameHistory history) {
        await().atMost(Duration.ofSeconds(3))
                .until(() -> persister.pendingCount() == 1);

        assertTrue(isPending(history.getGameId()));
    }

    @SuppressWarnings("unchecked")
    private Map<String, RetryContext> retryMap() {
        return (Map<String, RetryContext>) ReflectionTestUtils.getField(persister, "retryMap");
    }

    @SuppressWarnings("unchecked")
    private boolean isPending(String gameId) {
        Set<String> pendingGameIds =
                (Set<String>) ReflectionTestUtils.getField(
                        persister,
                        "pendingGameIds"
                );

        assert pendingGameIds != null;
        return pendingGameIds.contains(gameId);
    }

    private GameHistory createHistory() {
        return GameHistory.builder()
                .gameId("game-1")
                .whitePlayerId("white-player")
                .blackPlayerId("black-player")
                .build();
    }
}