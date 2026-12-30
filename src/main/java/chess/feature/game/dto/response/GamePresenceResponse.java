package chess.feature.game.dto.response;

import chess.engine.model.piece.Color;

/**
 * Người chơi đã đi vừa rời ván hoặc vừa quay lại.
 *
 * @param forfeitInMs còn bao lâu thì bị xử thua, null nếu họ đã quay lại.
 */
public record GamePresenceResponse(
        String gameId,
        Color color,
        Long forfeitInMs
) {
}
