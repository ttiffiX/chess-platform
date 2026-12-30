package chess.feature.game.event;

import chess.feature.game.dto.response.GamePresenceResponse;
import chess.feature.game.service.GameService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.security.Principal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Đang ở trong ván" = còn ít nhất một phiên STOMP subscribe topic của ván.
 */
@Component
@RequiredArgsConstructor
public class GamePresenceListener {

    private static final Pattern GAME_TOPIC = Pattern.compile("^/topic/game/([^/]+)$");

    private final GameService gameService;
    private final SimpMessagingTemplate messagingTemplate;

    @EventListener
    public void onSubscribe(SessionSubscribeEvent event) {
        Principal user = event.getUser();
        String destination = SimpMessageHeaderAccessor.getDestination(event.getMessage().getHeaders());
        String sessionId = SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders());

        if (user == null || destination == null) {
            return;
        }

        Matcher matcher = GAME_TOPIC.matcher(destination);
        if (matcher.matches()) {
            gameService.playerConnected(matcher.group(1), user.getName(), sessionId)
                    .ifPresent(this::broadcast);
        }
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        Principal user = event.getUser();

        if (user != null) {
            gameService.playerDisconnected(user.getName(), event.getSessionId())
                    .ifPresent(this::broadcast);
        }
    }

    private void broadcast(GamePresenceResponse presence) {
        messagingTemplate.convertAndSend("/topic/game/" + presence.gameId(), presence);
    }
}
