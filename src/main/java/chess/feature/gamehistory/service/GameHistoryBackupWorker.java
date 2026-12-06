package chess.feature.gamehistory.service;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.feature.gamehistory.entity.GameHistory;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Component
@RequiredArgsConstructor
public class GameHistoryBackupWorker {

    private static final int WORKER_COUNT = 4;
    private static final int QUEUE_CAPACITY = 1000;

    private final GameHistoryBackupService backupService;
    private final RedisAvailabilityLogger redisAvailabilityLogger;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            WORKER_COUNT,
            WORKER_COUNT,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            createThreadFactory(),
            new ThreadPoolExecutor.AbortPolicy()
    );

    public void submit(GameHistory history, long stateVersion) {
        try {
            executor.execute(() -> save(history, stateVersion));
        } catch (RejectedExecutionException e) {
            log.warn(
                    "Game history backup queue full, dropping snapshot gameId={} stateVersion={}",
                    history.getGameId(),
                    stateVersion
            );
        }
    }

    public void save(GameHistory history, long stateVersion) {
        try {
            boolean updated = backupService.save(history, stateVersion);
            redisAvailabilityLogger.onAvailable("game-history-backup");
            if (!updated) {
                log.debug(
                        "Skipped outdated game history snapshot gameId={} stateVersion={}",
                        history.getGameId(),
                        stateVersion
                );
            }
        } catch (RedisConnectionFailureException | QueryTimeoutException ex) {
            redisAvailabilityLogger.onUnavailable("game-history-backup", ex);
        } catch (Exception e) {
            log.error(
                    "Unexpected game history backup failure gameId={} stateVersion={}",
                    history.getGameId(),
                    stateVersion,
                    e
            );
        }
    }

    private static ThreadFactory createThreadFactory() {
        AtomicInteger counter = new AtomicInteger(1);

        return runnable -> new Thread(
                runnable,
                "game-history-backup-" + counter.getAndIncrement()
        );
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();

        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}