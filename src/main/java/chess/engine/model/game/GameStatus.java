package chess.engine.model.game;

public enum GameStatus {
    IN_PROGRESS,
    CHECKMATE,
    STALEMATE,
    DRAW_INSUFFICIENT_MATERIAL,
    DRAW_FIFTY_MOVE_RULE,
    DRAW_THREEFOLD_REPETITION,
    DRAW_BY_AGREEMENT,
    RESIGNED,
    TIMED_OUT,
    ABANDONED,      // rời ván quá lâu sau khi đã đi: bị xử thua
    ABORTED         // rời ván trước nước đầu của mình: hủy, không ai thắng
}
