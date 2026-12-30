package chess.engine.rules;

import chess.engine.model.Move;
import chess.engine.model.Position;
import chess.engine.model.game.Game;
import chess.engine.model.piece.Color;
import chess.engine.model.piece.PieceType;
import chess.engine.utils.FenUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

class PromotionPieceRuleTest {

    @ParameterizedTest(name = "{0}: {2}{3}")
    @CsvSource(delimiter = '|', value = {
            "Nước thường  | rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1     | e2 | e4",
            "Nhập thành   | r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1                         | e1 | g1",
            "Qua đường    | rnbqkbnr/ppp1p1pp/8/3pPp2/8/8/PPPP1PPP/RNBQKBNR w KQkq f6 0 3 | e5 | f6",
    })
    @DisplayName("Nước không phải phong cấp mà kèm quân phong thì bị từ chối, bàn cờ giữ nguyên")
    void rejectsPromotionPieceOnNonPromotionMove(String name, String fen, String from, String to) {
        for (PieceType type : PieceType.values()) {
            Game game = new Game(FenUtils.parseFen(fen));

            var result = game.move(new Move(position(from), position(to), type.getPiece(Color.WHITE)));

            assertFalse(result.valid(), "phải từ chối " + type);
            assertEquals(fen, game.getCurrentFEN());
        }
    }

    @ParameterizedTest
    @EnumSource(value = PieceType.class, names = {"QUEEN", "ROOK", "BISHOP", "KNIGHT"})
    @DisplayName("Phong cấp thật vẫn hợp lệ")
    void acceptsRealPromotion(PieceType type) {
        Game game = new Game(FenUtils.parseFen("4k3/P7/8/8/8/8/8/4K3 w - - 0 1"));

        var result = game.move(new Move(position("a7"), position("a8"), type.getPiece(Color.WHITE)));

        assertTrue(result.valid());
    }

    private static Position position(String square) {
        return new Position(square.charAt(0), square.charAt(1) - '0');
    }
}
