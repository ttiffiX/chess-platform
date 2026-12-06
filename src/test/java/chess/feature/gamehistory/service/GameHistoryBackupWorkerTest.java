package chess.feature.gamehistory.service;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.feature.gamehistory.entity.GameHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameHistoryBackupWorkerTest {

    @Mock
    private GameHistoryBackupService backupService;

    @InjectMocks
    private GameHistoryBackupWorker worker;

    @Mock
    private RedisAvailabilityLogger redisAvailabilityLogger;

    @AfterEach
    void tearDown() {
        worker.shutdown();
    }

    @Test
    void submit_ShouldExecuteBackupAsynchronously() throws Exception {
        GameHistory history = GameHistory.builder()
                .gameId("game-1")
                .build();

        long stateVersion = 15L;

        CountDownLatch backupStarted = new CountDownLatch(1);
        CountDownLatch allowBackupToFinish = new CountDownLatch(1);

        doAnswer(_ -> {
            backupStarted.countDown();

            if (!allowBackupToFinish.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Backup was not released in time");
            }

            return true;
        }).when(backupService).save(history, stateVersion);

        CompletableFuture<Void> submitCall = CompletableFuture.runAsync(
                () -> worker.submit(history, stateVersion)
        );

        try {
            assertTrue(
                    backupStarted.await(5, TimeUnit.SECONDS),
                    "Backup task should have started"
            );

            // submit() phải trả về dù backup vẫn đang chạy.
            submitCall.get(1, TimeUnit.SECONDS);

            assertEquals(1, allowBackupToFinish.getCount());
        } finally {
            allowBackupToFinish.countDown();
        }

        verify(redisAvailabilityLogger, timeout(2000))
                .onAvailable("game-history-backup");

        verify(backupService, timeout(2000))
                .save(history, stateVersion);
    }
}
