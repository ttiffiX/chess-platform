package chess.feature.gamehistory.service;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.model.RetryContext;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.convert.ConversionException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.mapping.MappingException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class GameHistoryPersister {
    private static final int MAX_ATTEMPTS = 8;
    private static final Duration MAX_AGE = Duration.ofMinutes(30);
    private static final long BASE_MS = 1_000, MAX_MS = 60_000;
    private final Set<String> pendingGameIds = ConcurrentHashMap.newKeySet();

    private final GameHistoryService historyService;
    private final GameHistoryBackupService backupService;
    private final RedisAvailabilityLogger redisAvailabilityLogger;
    private final Map<String, RetryContext> retryMap = new ConcurrentHashMap<>();   // sổ chờ
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1000));

    /**
     * Chỉ đưa việc vào hàng đợi rồi về ngay.
     */
    public void submit(GameHistory gameHistory) {
        String gameId = gameHistory.getGameId();

        // Đã có task đang chờ, đang chạy hoặc đang retry.
        if (!pendingGameIds.add(gameId)) {
            log.debug(
                    "Skipped duplicate game history submission gameId={}",
                    gameId
            );
            return;
        }

        Instant now = Instant.now();
        RetryContext first = new RetryContext(gameHistory, 0, now, now);
        try {
            executor.execute(() -> attempt(first));
        } catch (RejectedExecutionException e) {
            retryMap.put(gameId, first);

            log.warn(
                    "Game history executor queue full; deferred gameId={}",
                    gameId
            );
        }
    }

    /**
     * Scheduler gọi mỗi vài giây.
     */
    public void retryDue() {
        Instant now = Instant.now();
        for (RetryContext context : retryMap.values()) {
            if (context.nextAt().isAfter(now)) continue;

            String gameId = context.gameHistory().getGameId();

            if (retryMap.remove(gameId, context)) {   // chỉ một thread giành được
                try {
                    executor.execute(() -> attempt(context));
                } catch (RejectedExecutionException e) {
                    retryMap.putIfAbsent(gameId, context);
                }
            }
        }
    }

    private void attempt(RetryContext context) {
        String id = context.gameHistory().getGameId();
        try {
            historyService.saveGameHistory(context.gameHistory());
            retryMap.remove(id);
            try {
                backupService.markPersisted(id);
            } catch (RedisConnectionFailureException | QueryTimeoutException ex) {
                redisAvailabilityLogger.onUnavailable("game-history-persister", ex);
            }

            pendingGameIds.remove(id);

            log.info(
                    "Game history saved gameId={} status={} plyCount={} attempts={}",
                    id,
                    context.gameHistory().getStatus(),
                    context.gameHistory().getPlyCount(),
                    context.attempts() + 1
            );

        } catch (Exception e) {
            int attempts = context.attempts() + 1;
            Instant now = Instant.now();
            boolean giveUp = isPermanent(e) || attempts >= MAX_ATTEMPTS
                    || Duration.between(context.firstAt(), now).compareTo(MAX_AGE) > 0;
            if (giveUp) {
                retryMap.remove(id);

                try {
                    backupService.markGiveUp(
                            id,
                            e.getClass().getSimpleName()
                    );
                } catch (RedisConnectionFailureException | QueryTimeoutException ex) {
                    redisAvailabilityLogger.onUnavailable("game-history-persister", ex);
                }

                pendingGameIds.remove(id);

                log.error(
                        "Game history permanently failed gameId={} gameHistory={} attempts={}",
                        id,
                        context.gameHistory(),
                        attempts,
                        e
                );

                return;
            }
            retryMap.put(id, new RetryContext(context.gameHistory(), attempts, context.firstAt(),
                    now.plusMillis(backoffMs(attempts))));
            log.warn("Save game history failed id={} attempt={}", id, attempts, e);
        }
    }

    private boolean isPermanent(Exception e) {   // chỉ liệt kê lỗi chắc chắn thử lại vô ích, bổ sung dần
        return e instanceof IllegalArgumentException
                || e instanceof MappingException
                || e instanceof ConversionException
                || e instanceof DuplicateKeyException;
    }

    private long backoffMs(int attempts) {   // 1s, 2s, 4s… trần 60s, cộng jitter
        long ms = Math.min(MAX_MS, BASE_MS * (1L << Math.min(attempts - 1, 10)));
        return ms + ThreadLocalRandom.current().nextLong(ms / 4 + 1);
    }

    public int pendingCount() {
        return retryMap.size();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (executor.awaitTermination(10, TimeUnit.SECONDS)) {
                log.info(
                        "Game history persister stopped gracefully. pendingRetries={}",
                        retryMap.size()
                );
                return;
            }

            int queuedTasks = executor.shutdownNow().size();

            log.warn(
                    "Game history persister shutdown timed out. " +
                            "Interrupted running tasks and cancelled queued tasks. " +
                            "queuedTasks={} pendingRetries={}",
                    queuedTasks,
                    retryMap.size()
            );
        } catch (InterruptedException e) {
            int queuedTasks = executor.shutdownNow().size();

            log.warn(
                    "Game history persister shutdown interrupted. " +
                            "queuedTasks={} pendingRetries={}",
                    queuedTasks,
                    retryMap.size(),
                    e
            );

            Thread.currentThread().interrupt();
        }
    }
}
