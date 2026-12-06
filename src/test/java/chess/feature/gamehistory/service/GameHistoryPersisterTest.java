
package chess.feature.gamehistory.service;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.feature.gamehistory.entity.GameHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameHistoryPersisterTest {

    @Mock
    private GameHistoryService historyService;

    @Mock
    private GameHistoryBackupService backupService;

    private GameHistoryPersister persister;

    @Mock
    private RedisAvailabilityLogger redisAvailabilityLogger;

    @BeforeEach
    void setUp() {
        persister = new GameHistoryPersister(
                historyService,
                backupService,
                redisAvailabilityLogger
        );
    }

    @AfterEach
    void tearDown() {
        persister.shutdown();
    }

    @Test
    void submit_ShouldSaveHistoryAndMarkPersisted() {
        GameHistory history = createHistory();

        persister.submit(history);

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
            persister.submit(history);

            assertTrue(taskStarted.await(3, TimeUnit.SECONDS));

            // Submit lần thứ hai khi task đầu tiên vẫn đang chạy.
            persister.submit(history);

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

        persister.submit(history);

        // Lần đầu thất bại và được đưa vào retryMap.
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(1, attempts.get());
            assertEquals(1, persister.pendingCount());
        });

        // Chủ động chạy retryDue(), không cần Spring Scheduler.
        await()
                .pollInterval(Duration.ofMillis(50))
                .atMost(Duration.ofSeconds(4))
                .untilAsserted(() -> {
                    persister.retryDue();
                    assertEquals(2, attempts.get());
                });

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            verify(backupService).markPersisted(history.getGameId());

            assertEquals(0, persister.pendingCount());
            assertFalse(isPending(history.getGameId()));
        });

        verify(historyService, times(2)).saveGameHistory(history);
    }

    @Test
    void submit_ShouldMarkGiveUpWhenPermanentFailureOccurs() {
        GameHistory history = createHistory();

        doThrow(new IllegalArgumentException("Invalid history"))
                .when(historyService).saveGameHistory(history);

        persister.submit(history);

        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            verify(backupService).markGiveUp(
                    history.getGameId(),
                    "IllegalArgumentException"
            );

            assertEquals(0, persister.pendingCount());
            assertFalse(isPending(history.getGameId()));
        });

        verify(backupService, never())
                .markPersisted(history.getGameId());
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

        persister.submit(history);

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
        persister.submit(history);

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

        persister.submit(history);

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