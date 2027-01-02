package chess.security.ratelimit;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Danh sách luật rate limit. Con số của từng luật nằm trong {@code app.rate-limit.rules}.
 * Mỗi luật có xô riêng cho từng IP hoặc user.
 */
@Getter
@RequiredArgsConstructor
public enum RateLimitRule {
    STOMP_SEND(Scope.USER),      // mọi message STOMP SEND
    OAUTH_LOGIN(Scope.IP),
    AUTH_TOKEN(Scope.IP),
    WS_HANDSHAKE(Scope.IP),
    REPLAY(Scope.USER),
    ANALYSIS_MOVE(Scope.USER),
    API(Scope.USER);             // mặc định cho API không chọn luật riêng

    /** Xô được tính theo cái gì. */
    public enum Scope {
        IP, USER
    }

    private final Scope scope;
}
