package chess.feature.game.event;

import chess.engine.model.piece.Color;
import chess.feature.game.dto.response.GamePresenceResponse;
import chess.feature.game.service.GameService;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.security.Principal;
import java.util.Optional;

import static org.mockito.Mockito.*;

class GamePresenceListenerTest {

    private final GameService gameService = mock(GameService.class);
    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final GamePresenceListener listener = new GamePresenceListener(gameService, messagingTemplate);
    private final Principal user = () -> "user-1";

    private Message<byte[]> message(String destination) {
        SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create();
        accessor.setSessionId("s1");
        accessor.setDestination(destination);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    void subscribeToGameTopic_MarksPlayerConnected() {
        listener.onSubscribe(new SessionSubscribeEvent(this, message("/topic/game/g1"), user));

        verify(gameService).playerConnected("g1", "user-1", "s1");
    }

    @Test
    void subscribeToOtherDestination_Ignored() {
        listener.onSubscribe(new SessionSubscribeEvent(this, message("/user/queue/errors"), user));

        verifyNoInteractions(gameService);
    }

    @Test
    void disconnect_MarksPlayerDisconnected() {
        listener.onDisconnect(new SessionDisconnectEvent(
                this, message(null), "s1", CloseStatus.NORMAL, user));

        verify(gameService).playerDisconnected("user-1", "s1");
    }

    @Test
    void disconnectWithCountdown_BroadcastsToGameTopic() {
        GamePresenceResponse presence = new GamePresenceResponse("g1", Color.WHITE, 30_000L);
        when(gameService.playerDisconnected("user-1", "s1")).thenReturn(Optional.of(presence));

        listener.onDisconnect(new SessionDisconnectEvent(
                this, message(null), "s1", CloseStatus.NORMAL, user));

        verify(messagingTemplate).convertAndSend("/topic/game/g1", presence);
    }

    @Test
    void disconnectBeforeAuthentication_Ignored() {
        listener.onDisconnect(new SessionDisconnectEvent(
                this, message(null), "s1", CloseStatus.NORMAL));

        verifyNoInteractions(gameService);
    }
}
