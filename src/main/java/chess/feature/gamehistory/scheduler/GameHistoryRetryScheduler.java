package chess.feature.gamehistory.scheduler;

import chess.engine.model.game.GameStatus;
import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.model.GameInterruptionReason;
import chess.feature.gamehistory.service.GameHistoryBackupService;
import chess.feature.gamehistory.service.GameHistoryPersister;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
        List<String> gameIds;

        try {
            gameIds = backupService.findBackupGameIds();
        } catch (Exception e) {
            log.error("Cannot scan Redis game history backups", e);
            return;
        }

        String currentBootId = backupService.getCurrentBootId();
        int submitted = 0;

        for (String gameId : gameIds) {
            try {
                GameHistoryBackupService.BackupSnapshot snapshot =
                        backupService.findBackup(gameId);

                if (snapshot == null || snapshot.persisted()) {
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

                persister.submit(history);
                submitted++;

            } catch (Exception e) {
                log.error(
                        "Failed to process Redis game backup gameId={}",
                        gameId,
                        e
                );
            }
        }

        if (submitted > 0) {
            log.debug(
                    "Submitted {} game history backups for MongoDB persistence",
                    submitted
            );
        }
    }
}
