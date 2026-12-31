package chess.feature.matchmaking.event;

import chess.feature.matchmaking.service.MatchmakingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.user.SimpSession;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.Set;

import static org.mockito.Mockito.*;

class MatchmakingPresenceListenerTest {

    private static final String USER_ID = "user-1";

    private final MatchmakingService matchmakingService = mock(MatchmakingService.class);
    private final SimpUserRegistry userRegistry = mock(SimpUserRegistry.class);
    private final MatchmakingPresenceListener listener =
            new MatchmakingPresenceListener(matchmakingService, userRegistry);

    @Test
    @DisplayName("Còn phiên khác thì vẫn giữ trong hàng chờ")
    void keepsPlayerWhileAnotherSessionIsOpen() {
        givenRegisteredSessions("session-a", "session-b");

        listener.onDisconnect(disconnectOf("session-a"));

        verifyNoInteractions(matchmakingService);
    }

    @Test
    @DisplayName("Registry còn giữ phiên vừa đóng thì vẫn tính là đã hết phiên")
    void removesPlayerWhenOnlyTheClosingSessionIsLeft() {
        givenRegisteredSessions("session-a");

        listener.onDisconnect(disconnectOf("session-a"));

        verify(matchmakingService).removePlayer(USER_ID);
    }

    @Test
    @DisplayName("Registry đã xóa user thì gỡ khỏi hàng chờ")
    void removesPlayerWhenRegistryNoLongerKnowsUser() {
        listener.onDisconnect(disconnectOf("session-a"));

        verify(matchmakingService).removePlayer(USER_ID);
    }

    @Test
    @DisplayName("Phiên chưa đăng nhập thì bỏ qua")
    void ignoresAnonymousSession() {
        listener.onDisconnect(mock(SessionDisconnectEvent.class));

        verifyNoInteractions(matchmakingService);
    }

    private void givenRegisteredSessions(String... sessionIds) {
        Set<SimpSession> sessions = java.util.Arrays.stream(sessionIds)
                .map(id -> {
                    SimpSession session = mock(SimpSession.class);
                    when(session.getId()).thenReturn(id);
                    return session;
                })
                .collect(java.util.stream.Collectors.toSet());

        SimpUser user = mock(SimpUser.class);
        when(user.getSessions()).thenReturn(sessions);
        when(userRegistry.getUser(USER_ID)).thenReturn(user);
    }

    private SessionDisconnectEvent disconnectOf(String sessionId) {
        SessionDisconnectEvent event = mock(SessionDisconnectEvent.class);
        when(event.getUser()).thenReturn(() -> USER_ID);
        when(event.getSessionId()).thenReturn(sessionId);
        return event;
    }
}
