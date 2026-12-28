package chess.feature.gamehistory.model;

import chess.feature.gamehistory.entity.GameHistory;

import java.time.Instant;

/**
 * stateVersion = null: ván được khôi phục từ Redis.
 */
public record RetryContext(GameHistory gameHistory, Long stateVersion,
                           int attempts, Instant nextAt) {
}
