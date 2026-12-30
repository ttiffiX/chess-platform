package chess.feature.game.session;

import chess.engine.model.game.Game;
import chess.engine.model.piece.Color;
import chess.feature.game.model.Record;
import chess.feature.game.model.TimeControl;
import lombok.AccessLevel;
import lombok.Getter;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Getter
public class GameSession {
    @Getter(AccessLevel.NONE)
    private final ReentrantLock lock = new ReentrantLock();

    private final String gameId;
    private final Game game;
    private final ChessClock clock;
    private final List<Record> history = new ArrayList<>();

    private final String whitePlayerId;
    private final String blackPlayerId;

    private Color drawOfferedBy;

    private long stateVersion; // Phiên bản trạng thái của game session, dùng để đồng bộ trạng thái giữa server và client.
    private final Instant createdAt;
    private Instant endedAt;

    // Các phiên STOMP đang xem ván, theo từng màu. Giữ tập id thay vì cờ boolean vì khi F5
    // phiên mới có thể đến trước khi phiên cũ đóng, và một người có thể mở nhiều tab.
    @Getter(AccessLevel.NONE)
    private final Map<Color, Set<String>> connections = new EnumMap<>(Color.class);

    // Thời điểm bắt đầu vắng mặt. Không có entry nghĩa là đang kết nối.
    @Getter(AccessLevel.NONE)
    private final Map<Color, Instant> disconnectedSince = new EnumMap<>(Color.class);

    public GameSession(TimeControl timeControl, String whitePlayerId, String blackPlayerId) {
        this.gameId = UUID.randomUUID().toString();
        this.game = new Game();
        this.createdAt = Instant.now();
        this.whitePlayerId = whitePlayerId;
        this.blackPlayerId = blackPlayerId;
        this.clock = new ChessClock(timeControl);
        this.stateVersion = 0;
        this.history.add(new Record(
                null,
                getFEN(),
                null,
                game.isInCheck(),
                null
        ));

        // Chưa ai vào ván: thời gian chờ tính từ lúc tạo.
        for (Color color : Color.values()) {
            connections.put(color, new HashSet<>());
            disconnectedSince.put(color, createdAt);
        }
    }

    /** @return true nếu người này đang vắng mặt và vừa quay lại. */
    public boolean connect(Color color, String sessionId) {
        connections.get(color).add(sessionId);
        return disconnectedSince.remove(color) != null;
    }

    /** @return true nếu đó là phiên cuối cùng, tức người này bắt đầu vắng mặt. */
    public boolean disconnect(Color color, String sessionId, Instant now) {
        Set<String> sessionIds = connections.get(color);

        if (sessionIds.remove(sessionId) && sessionIds.isEmpty()) {
            disconnectedSince.put(color, now);
            return true;
        }

        return false;
    }

    /**
     * Kết thúc ván nếu có người vắng mặt quá hạn: hủy nếu họ chưa đi, xử thua nếu đã đi.
     *
     * @return màu của người bỏ ván, hoặc null nếu ván không thay đổi.
     */
    public Color checkAbandonAndUpdate(Instant now, Duration abortGrace, Duration forfeitGrace) {
        if (game.isGameOver()) {
            return null;
        }

        // Nhiều người cùng quá hạn: xét người hết hạn trước, bằng nhau thì xét bên đang tới lượt.
        Color leaver = null;
        Instant earliestDeadline = null;
        Color turn = game.getCurrentTurn();

        for (Color color : List.of(turn, turn.opposite())) {
            Instant since = disconnectedSince.get(color);
            if (since == null) {
                continue;
            }

            Instant deadline = since.plus(hasMoved(color) ? forfeitGrace : abortGrace);

            if (!now.isBefore(deadline)
                    && (earliestDeadline == null || deadline.isBefore(earliestDeadline))) {
                leaver = color;
                earliestDeadline = deadline;
            }
        }

        if (leaver == null) {
            return null;
        }

        if (hasMoved(leaver)) {
            game.abandon(leaver);
        } else {
            game.abort();
        }

        finalizeGameIfOver(now);
        return leaver;
    }

    public boolean hasMoved(Color color) {
        // Trắng đi ply 1, Đen đi ply 2.
        return getPlyCount() >= (color == Color.WHITE ? 1 : 2);
    }

    public <T> T locked(Supplier<T> action) {
        lock.lock();
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    }

    public void runLocked(Runnable action) {
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    public List<Record> getHistory() {
        return new ArrayList<>(history);
    }

    public Record getLastHistory() {
        return history.getLast();
    }

    public void addHistory(String uci) {
        this.history.add(new Record(
                uci,
                getFEN(),
                game.getCapturedPiece(),
                game.isInCheck(),
                clock.isTimed() ? clock.getStoredRemainingMs(game.getCurrentTurn().opposite()) : null
        ));
    }

    public String getFEN() {
        return game.getCurrentFEN();
    }

    public void offerDraw(Color playerColor) {
        this.drawOfferedBy = playerColor;
    }

    public void clearDrawOffer() {
        this.drawOfferedBy = null;
    }

    public Color getPlayerColor(String playerId) {
        if (whitePlayerId.equals(playerId)) {
            return Color.WHITE;
        }

        if (blackPlayerId.equals(playerId)) {
            return Color.BLACK;
        }

        return null;
    }

    public void startClock(Instant now) {
        clock.start(game.getCurrentTurn(), now);
    }

    public void completeMove(Color moveColor, Instant moveReceivedAt, Instant nextTurnStartedAt) {
        clock.completeMove(moveColor, moveReceivedAt, nextTurnStartedAt);
    }

    public void stopClock(Instant now) {
        clock.stop(now);
    }

    public boolean checkTimeoutAndUpdate(Instant now) {
        if (game.isGameOver() || !clock.isTimedOut(now)) {
            return false;
        }
        game.isTimedOut(clock.getActiveColor());

        finalizeGameIfOver(now);
        return true;
    }

    public Long getTurnStartedAt() {
        return clock.getLastTimestamp() != null ? clock.getLastTimestamp().toEpochMilli() : null;
    }

    public Long getWhiteRemainingMs() {
        return clock.getWhiteRemainingMs();
    }

    public Long getBlackRemainingMs() {
        return clock.getBlackRemainingMs();
    }

    public boolean finalizeGameIfOver(Instant now) {
        if (!game.isGameOver()) {
            return false;
        }
        stopClock(now);
        clearDrawOffer();
        endedAt = now;
        return true;
    }

    public void incrementStateVersion() {
        stateVersion = stateVersion + 1;
    }

    public String getMovesToString() {
        return history.stream()
                .map(Record::move)
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" "));
    }

    public long[] getClocksMs() {
        if (!clock.isTimed()) {
            return null;
        }

        long[] clocksMs = new long[history.size() - 1];
        for (int i = 1; i < history.size(); i++) {
            Long remainingMs = history.get(i).moverClockAfterMs();
            clocksMs[i - 1] = remainingMs != null ? remainingMs : 0L;
        }
        return clocksMs;
    }

    public int getPlyCount() {
        return history.size() - 1; // history[0] là trạng thái ban đầu, không tính vào ply count
    }
}