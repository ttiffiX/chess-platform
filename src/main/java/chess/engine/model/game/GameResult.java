package chess.engine.model.game;

import chess.engine.model.piece.Color;

import java.util.Objects;

public record GameResult(GameStatus status, Color winner) {
    public GameResult {
        Objects.requireNonNull(status, "Game status must not be null");

        if (status == GameStatus.IN_PROGRESS && winner != null) {
            throw new IllegalArgumentException("Winner must be null when the game is in progress");
        }

        boolean isDecisiveWin = (status == GameStatus.CHECKMATE
                || status == GameStatus.RESIGNED
                || status == GameStatus.TIMED_OUT
                || status == GameStatus.ABANDONED);
        if (isDecisiveWin && winner == null) {
            throw new IllegalArgumentException("Winner cannot be null when game is won");
        }

        // Hòa hoặc hủy ván: không có người thắng.
        boolean hasNoWinner = (status != GameStatus.IN_PROGRESS && !isDecisiveWin);
        if (hasNoWinner && winner != null) {
            throw new IllegalArgumentException("Winner must be null on a draw or an aborted game");
        }
    }

    public static GameResult inProgress() {
        return new GameResult(GameStatus.IN_PROGRESS, null);
    }

    public static GameResult checkmate(Color winner) {
        return new GameResult(GameStatus.CHECKMATE, winner);
    }

    public static GameResult draw(GameStatus drawStatus) {
        return new GameResult(drawStatus, null);
    }

    public static GameResult resigned(Color winner) {
        return new GameResult(GameStatus.RESIGNED, winner);
    }

    public static GameResult timedOut(Color winner) {
        return new GameResult(GameStatus.TIMED_OUT, winner);
    }

    public static GameResult abandoned(Color winner) {
        return new GameResult(GameStatus.ABANDONED, winner);
    }

    public static GameResult aborted() {
        return new GameResult(GameStatus.ABORTED, null);
    }
}
