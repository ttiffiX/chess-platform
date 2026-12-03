package chess.feature.gamehistory.model;

import chess.feature.gamehistory.entity.GameHistory;

import java.time.Instant;

public record RetryContext(GameHistory gameHistory,
                           int attempts, Instant firstAt, Instant nextAt) {
}
