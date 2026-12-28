package chess.feature.gamehistory.service;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.model.RetryContext;
import com.mongodb.MongoConnectionPoolClearedException;
import com.mongodb.MongoInterruptedException;
import com.mongodb.MongoNodeIsRecoveringException;
import com.mongodb.MongoNotPrimaryException;
import com.mongodb.MongoSecurityException;
import com.mongodb.MongoServerUnavailableException;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.convert.ConversionException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.mapping.MappingException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class GameHistoryPersister {
    private static final int MAX_ATTEMPTS = 3;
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
    public void submit(GameHistory gameHistory, long stateVersion) {
        enqueue(gameHistory, stateVersion);
    }

    /**
     * Ván do scheduler đọc từ Redis: Redis đã giữ sẵn bản backup.
     */
    public void submitRecovered(GameHistory gameHistory) {
        enqueue(gameHistory, null);
    }

    private void enqueue(GameHistory gameHistory, Long stateVersion) {
        String gameId = gameHistory.getGameId();

        // Đã có task đang chờ, đang chạy hoặc đang retry.
        if (!pendingGameIds.add(gameId)) {
            log.debug(
                    "Skipped duplicate game history submission gameId={}",
                    gameId
            );
            return;
        }

        RetryContext first = new RetryContext(gameHistory, stateVersion, 0, Instant.now());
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
        String gameId = context.gameHistory().getGameId();

        // 1. MongoDB là thao tác chính.
        try {
            historyService.saveGameHistory(context.gameHistory());

        } catch (Exception ex) {
            handleMongoFailure(context, ex);
            return;
        }

        // 2. MongoDB đã lưu thành công.
        // Redis chỉ cập nhật trạng thái backup, không ảnh hưởng kết quả Mongo.
        markPersistedBestEffort(gameId);

        // 3. Hoàn thành công việc.
        retryMap.remove(gameId);
        pendingGameIds.remove(gameId);

        log.info(
                "Game history saved gameId={} status={} plyCount={} attempts={}",
                gameId,
                context.gameHistory().getStatus(),
                context.gameHistory().getPlyCount(),
                context.attempts() + 1
        );
    }

    private void handleMongoFailure(
            RetryContext context,
            Exception ex
    ) {
        String gameId = context.gameHistory().getGameId();

        int attempts = context.attempts() + 1;

        boolean permanent = isPermanent(ex);

        // Trước khi bỏ khỏi RAM, Redis phải đang giữ bản cuối.
        if ((permanent || attempts >= MAX_ATTEMPTS) && isSafeInRedis(context)) {
            boolean waitForMongo = !permanent && isMongoUnavailable(ex);

            // Lỗi dữ liệu hoặc lỗi lạ: dừng lại, giữ payload để khôi phục tay.
            if (!waitForMongo) {
                markGiveUpBestEffort(gameId, ex);
            }

            retryMap.remove(gameId);
            pendingGameIds.remove(gameId);

            if (waitForMongo) {
                log.warn(
                        "Save game history failed, left to Redis recovery gameId={} attempts={}",
                        gameId,
                        attempts,
                        ex
                );
            } else {
                log.error(
                        "Game history permanently failed gameId={} status={} attempts={}",
                        gameId,
                        context.gameHistory().getStatus(),
                        attempts,
                        ex
                );
            }

            return;
        }

        // Đưa vào retry queue. Redis chưa giữ được bản cuối thì RAM là nơi duy nhất còn lại.
        RetryContext next = new RetryContext(
                context.gameHistory(),
                context.stateVersion(),
                attempts,
                Instant.now().plusMillis(backoffMs(attempts))
        );

        retryMap.put(gameId, next);

        log.warn(
                "Save game history failed gameId={} attempt={}",
                gameId,
                attempts,
                ex
        );
    }

    /**
     * Ghi bù bản cuối lên Redis. Không ném lỗi nghĩa là Redis đang giữ bản cuối:
     * script Lua ghi đè snapshot cũ, hoặc bỏ qua vì bản cuối đã có sẵn.
     */
    private boolean isSafeInRedis(RetryContext context) {
        if (context.stateVersion() == null) {
            return true;
        }

        try {
            backupService.save(context.gameHistory(), context.stateVersion());

            redisAvailabilityLogger.onAvailable("game-history-persister");
            return true;

        } catch (RedisConnectionFailureException | QueryTimeoutException ex) {

            redisAvailabilityLogger.onUnavailable("game-history-persister", ex);

        } catch (Exception ex) {

            log.error("Unexpected error backing up game history gameId={}",
                    context.gameHistory().getGameId(), ex);
        }

        return false;
    }

    private void markPersistedBestEffort(String gameId) {
        try {
            backupService.markPersisted(gameId);

            redisAvailabilityLogger.onAvailable("game-history-persister");
        } catch (RedisConnectionFailureException | QueryTimeoutException ex) {

            redisAvailabilityLogger.onUnavailable("game-history-persister", ex);
        } catch (Exception ex) {

            log.error("Unexpected error marking game history as PERSISTED gameId={}", gameId, ex);
        }
    }

    private void markGiveUpBestEffort(
            String gameId,
            Exception mongoException
    ) {
        try {
            backupService.markGiveUp(gameId, mongoException.getClass().getSimpleName());

            redisAvailabilityLogger.onAvailable("game-history-persister");

        } catch (RedisConnectionFailureException | QueryTimeoutException ex) {

            redisAvailabilityLogger.onUnavailable("game-history-persister", ex);

        } catch (Exception ex) {

            log.error("Unexpected error marking game history as GIVE_UP gameId={}", gameId, ex);
        }
    }

    private boolean isPermanent(Exception e) {   // chỉ liệt kê lỗi chắc chắn thử lại vô ích, bổ sung dần
        return e instanceof IllegalArgumentException
                || e instanceof MappingException
                || e instanceof ConversionException
                || e instanceof DuplicateKeyException;
    }

    // Lỗi hạ tầng: dữ liệu không sai, chờ MongoDB là lưu được.
    private boolean isMongoUnavailable(Exception e) {
        return isInfrastructureError(e) || isInfrastructureError(e.getCause());
    }

    private boolean isInfrastructureError(Throwable e) {
        return e instanceof DataAccessResourceFailureException   // socket, timeout, không tìm thấy server
                || e instanceof PermissionDeniedDataAccessException
                || e instanceof MongoSecurityException
                || e instanceof MongoNotPrimaryException
                || e instanceof MongoNodeIsRecoveringException
                || e instanceof MongoConnectionPoolClearedException
                || e instanceof MongoServerUnavailableException
                || e instanceof MongoInterruptedException;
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
