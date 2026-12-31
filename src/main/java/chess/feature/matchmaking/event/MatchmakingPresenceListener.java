package chess.feature.matchmaking.event;

import chess.feature.matchmaking.service.MatchmakingService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;

/**
 * Người không còn phiên nào thì gỡ khỏi hàng chờ, tránh ghép đối thủ với người đã thoát.
 */
@Component
@RequiredArgsConstructor
public class MatchmakingPresenceListener {

    private final MatchmakingService matchmakingService;
    private final SimpUserRegistry userRegistry;

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        Principal user = event.getUser();

        if (user == null) {
            return;
        }

        SimpUser simpUser = userRegistry.getUser(user.getName());

        // Registry có thể chưa kịp xóa phiên vừa đóng nên phải loại nó ra.
        boolean hasOtherSession = simpUser != null && simpUser.getSessions().stream()
                .anyMatch(session -> !session.getId().equals(event.getSessionId()));

        if (!hasOtherSession) {
            matchmakingService.removePlayer(user.getName());
        }
    }
}
