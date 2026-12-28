package chess.feature.gamehistory.scheduler;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.engine.model.game.GameStatus;
import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.model.GameInterruptionReason;
import chess.feature.gamehistory.model.PersistenceState;
import chess.feature.gamehistory.service.GameHistoryBackupService;
import chess.feature.gamehistory.service.GameHistoryPersister;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Slf4j
@Component
@RequiredArgsConstructor
public class GameHistoryRetryScheduler {
    private final GameHistoryPersister persister;
    private final GameHistoryBackupService backupService;
    private final RedisAvailabilityLogger redisAvailabilityLogger;

    @Scheduled(fixedDelayString = "${app.game.retry-tick-ms:5000}")
    public void retryMongo() {
        try {
            persister.retryDue();
            int pending = persister.pendingCount();
            if (pending > 0) log.debug("{} game histories waiting for retry", pending);
        } catch (Exception e) {
            log.error("Game history retry tick failed", e);
        }
    }

    @Scheduled(fixedDelayString = "${app.game.recovery-tick-ms:30000}")
    public void recoverFromRedis() {
        // MongoDB đang sập: nạp ván từ Redis cũng không lưu được.
        if (persister.isMongoCircuitOpen()) {
            return;
        }

        List<String> gameIds;

        try {
            gameIds = backupService.findBackupGameIds();
        } catch (RedisConnectionFailureException | QueryTimeoutException ex) {
            redisAvailabilityLogger.onUnavailable("game-history-recovery", ex);
            return;

        } catch (Exception ex) {
            log.error("Unexpected error while scanning Redis game backups", ex);
            return;
        }

        String currentBootId = backupService.getCurrentBootId();
        int submitted = 0;

        for (String gameId : gameIds) {
            try {
                GameHistoryBackupService.BackupSnapshot snapshot =
                        backupService.findBackup(gameId);

                if (snapshot == null || snapshot.state() != PersistenceState.PENDING) {
                    continue;
                }

                GameHistory history = snapshot.history();

                if (history == null) {
                    continue;
                }

                boolean oldBoot = !Objects.equals(
                        currentBootId,
                        snapshot.bootId()
                );

                boolean inProgress =
                        history.getStatus() == GameStatus.IN_PROGRESS;

                // Game đang chơi thuộc boot hiện tại: bỏ qua.
                if (!oldBoot && inProgress) {
                    continue;
                }

                // Game đang chơi thuộc boot cũ: đánh dấu interrupted.
                if (oldBoot && inProgress) {
                    history = history.toBuilder()
                            .interruptionReason(
                                    GameInterruptionReason.SERVER_INTERRUPTED
                            )
                            .winner(null)
                            .endedAt(Instant.now())
                            .build();
                }

                persister.submitRecovered(history);
                submitted++;

            } catch (RedisConnectionFailureException | QueryTimeoutException ex) {
                redisAvailabilityLogger.onUnavailable("game-history-recovery", ex);
                return;

            } catch (Exception ex) {
                log.error("Failed to process Redis game backup gameId={}", gameId, ex);
            }
        }

        redisAvailabilityLogger.onAvailable("game-history-recovery");

        if (submitted > 0) {
            log.debug(
                    "Submitted {} game history backups for MongoDB persistence",
                    submitted
            );
        }
    }
}
