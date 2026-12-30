package chess.feature.game.service;

import chess.engine.model.game.GameStatus;
import chess.engine.model.piece.Color;
import chess.feature.game.dto.request.CreateGameRequest;
import chess.feature.game.dto.request.MoveRequest;
import chess.feature.game.dto.response.GameEventResponse;
import chess.feature.game.dto.response.GamePresenceResponse;
import chess.feature.game.event.GameFinishedEvent;
import chess.feature.game.session.GameSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

// Test tự đặt thời gian chờ: 10 giây trước nước đầu, 30 giây sau đó.
class GameDisconnectTest {

    private ApplicationEventPublisher eventPublisher;
    private GameService gameService;
    private GameSession session;
    private String white;
    private String black;

    @BeforeEach
    void setUp() {
        eventPublisher = mock(ApplicationEventPublisher.class);
        gameService = new GameService(eventPublisher);
        // Không có Spring nên @Value không chạy.
        ReflectionTestUtils.setField(gameService, "disconnectAbortSeconds", 10L);
        ReflectionTestUtils.setField(gameService, "disconnectForfeitSeconds", 30L);

        // Không giới hạn thời gian để đồng hồ không chen vào.
        session = gameService.createGame(new CreateGameRequest(0L, 0L, "user-1", "user-2"));
        white = session.getWhitePlayerId();
        black = session.getBlackPlayerId();
    }

    private void connect(String userId, String sessionId) {
        gameService.playerConnected(session.getGameId(), userId, sessionId);
    }

    private void connectBoth() {
        connect(white, "w1");
        connect(black, "b1");
    }

    private void move(String userId, String from, String to) {
        gameService.makeMove(session.getGameId(), new MoveRequest(from, to, null), userId);
    }

    private List<GameEventResponse> sweepAfter(long seconds) {
        return gameService.finishExpiredGames(Instant.now().plusSeconds(seconds));
    }

    private GameStatus status() {
        return session.getGame().getGameResult().status();
    }

    @Test
    @DisplayName("Rời ván trước nước đầu: hủy sau 10 giây, không lưu, tìm trận lại được")
    void leaveBeforeFirstMove_AbortsWithoutSaving() {
        connectBoth();
        gameService.playerDisconnected(black, "b1");

        assertTrue(sweepAfter(9).isEmpty());
        assertEquals(1, sweepAfter(11).size());

        assertEquals(GameStatus.ABORTED, status());
        assertNull(session.getGame().getGameResult().winner());
        assertFalse(gameService.hasActiveGame(white));
        assertFalse(gameService.hasActiveGame(black));
        verify(eventPublisher, never()).publishEvent(any(GameFinishedEvent.class));
    }

    @Test
    @DisplayName("Không bao giờ vào ván: hủy sau 10 giây kể từ lúc tạo")
    void neverJoined_Aborts() {
        connect(white, "w1");

        sweepAfter(11);

        assertEquals(GameStatus.ABORTED, status());
    }

    @Test
    @DisplayName("Trắng đã đi, Đen rời trước nước đầu của mình: vẫn là hủy")
    void blackLeavesBeforeOwnFirstMove_Aborts() {
        connectBoth();
        move(white, "e2", "e4");
        gameService.playerDisconnected(black, "b1");

        sweepAfter(11);

        assertEquals(GameStatus.ABORTED, status());
    }

    @Test
    @DisplayName("Rời ván sau khi đã đi: thua sau 30 giây và được lưu")
    void leaveAfterMoving_Forfeits() {
        connectBoth();
        move(white, "e2", "e4");
        move(black, "e7", "e5");
        gameService.playerDisconnected(white, "w1");

        assertTrue(sweepAfter(29).isEmpty());
        assertEquals(1, sweepAfter(31).size());

        assertEquals(GameStatus.ABANDONED, status());
        assertEquals(Color.BLACK, session.getGame().getGameResult().winner());
        verify(eventPublisher).publishEvent(any(GameFinishedEvent.class));
    }

    @Test
    @DisplayName("Đã đi rồi rời ván: báo đếm ngược, quay lại thì báo tắt")
    void presence_ReportedAfterMoving() {
        connectBoth();
        move(white, "e2", "e4");

        assertEquals(
                new GamePresenceResponse(session.getGameId(), Color.WHITE, 30_000L),
                gameService.playerDisconnected(white, "w1").orElseThrow());
        assertEquals(
                new GamePresenceResponse(session.getGameId(), Color.WHITE, null),
                gameService.playerConnected(session.getGameId(), white, "w2").orElseThrow());
    }

    @Test
    @DisplayName("Chưa đi nước nào thì không báo đếm ngược")
    void presence_SilentBeforeFirstMove() {
        connectBoth();
        move(white, "e2", "e4");

        assertTrue(gameService.playerDisconnected(black, "b1").isEmpty());
        assertTrue(gameService.playerConnected(session.getGameId(), black, "b2").isEmpty());
    }

    @Test
    @DisplayName("Còn tab khác hoặc mở thêm tab thì không báo")
    void presence_SilentWhileStillConnected() {
        connectBoth();
        move(white, "e2", "e4");

        assertTrue(gameService.playerConnected(session.getGameId(), white, "w2").isEmpty());
        assertTrue(gameService.playerDisconnected(white, "w1").isEmpty());
    }

    @Test
    @DisplayName("Quay lại trong hạn thì ván tiếp tục")
    void reconnectInTime_KeepsGame() {
        connectBoth();
        gameService.playerDisconnected(white, "w1");
        connect(white, "w2");

        assertTrue(sweepAfter(3600).isEmpty());
        assertEquals(GameStatus.IN_PROGRESS, status());
    }

    @Test
    @DisplayName("F5: phiên mới đến trước khi phiên cũ đóng thì không tính là rời ván")
    void newSessionBeforeOldCloses_KeepsGame() {
        connectBoth();
        connect(white, "w2");
        gameService.playerDisconnected(white, "w1");

        assertTrue(sweepAfter(3600).isEmpty());
    }

    @Test
    @DisplayName("Nhiều tab: chỉ tính khi tab cuối cùng đóng")
    void lastTabClosed_StartsCountdown() {
        connectBoth();
        connect(white, "w2");

        gameService.playerDisconnected(white, "w2");
        assertTrue(sweepAfter(3600).isEmpty());

        gameService.playerDisconnected(white, "w1");
        assertEquals(1, sweepAfter(11).size());
    }

    @Test
    @DisplayName("Đóng một phiên không xem ván thì không ảnh hưởng")
    void unrelatedSessionClosed_Ignored() {
        connectBoth();

        gameService.playerDisconnected(white, "lobby-session");

        assertTrue(sweepAfter(3600).isEmpty());
    }

    @Test
    @DisplayName("Hết giờ trên đồng hồ được xét trước mất kết nối")
    void timeoutWinsOverAbandon() {
        GameSession timed = gameService.createGame(new CreateGameRequest(1L, 0L, "user-3", "user-4"));

        List<GameEventResponse> ended = sweepAfter(60);

        assertTrue(ended.stream().anyMatch(e -> e.gameId().equals(timed.getGameId())));
        assertEquals(GameStatus.TIMED_OUT, timed.getGame().getGameResult().status());
    }

    @RepeatedTest(200)
    @DisplayName("Kết nối lại đua với quá hạn: ván tiếp tục hoặc kết thúc đúng một lần")
    void reconnectRacingExpiry_IsConsistent() {
        Instant later = Instant.now().plusSeconds(11);

        CompletableFuture<Void> reconnect = CompletableFuture.runAsync(this::connectBoth);
        CompletableFuture<List<GameEventResponse>> sweep =
                CompletableFuture.supplyAsync(() -> gameService.finishExpiredGames(later));

        reconnect.join();
        List<GameEventResponse> ended = sweep.join();

        assertEquals(ended.isEmpty(), status() == GameStatus.IN_PROGRESS);
        assertEquals(ended.size(), session.getStateVersion());
        assertTrue(gameService.finishExpiredGames(later).isEmpty());
    }
}
