package chess.security.websocket;

import chess.common.dto.ApiResponse;
import chess.exception.ErrorCode;
import chess.security.ratelimit.RateLimitRule;
import chess.security.ratelimit.RateLimitService;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.security.Principal;

/**
 * Giới hạn tốc độ SEND của mỗi user. Phải đứng sau interceptor xác thực để đã biết user là ai.
 */
@Slf4j
@Component
public class StompRateLimitInterceptor implements ChannelInterceptor {

    private final RateLimitService rateLimitService;
    private final SimpMessagingTemplate messagingTemplate;

    // @Lazy: messaging template do cấu hình message broker tạo ra, mà cấu hình đó lại cần interceptor này.
    public StompRateLimitInterceptor(
            RateLimitService rateLimitService,
            @Lazy SimpMessagingTemplate messagingTemplate
    ) {
        this.rateLimitService = rateLimitService;
        this.messagingTemplate = messagingTemplate;
    }

    @Override
    public Message<?> preSend(@NonNull Message<?> message, @NonNull MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);

        // Chỉ tính SEND. CONNECT, SUBSCRIBE và heartbeat đi qua.
        if (accessor == null || accessor.getCommand() != StompCommand.SEND) {
            return message;
        }

        Principal principal = accessor.getUser();

        // Chưa xác thực thì để các interceptor khác từ chối.
        if (principal == null
                || rateLimitService.tryConsume(RateLimitRule.STOMP_SEND, principal.getName()).isZero()) {
            return message;
        }

        if (rateLimitService.shouldLog(RateLimitRule.STOMP_SEND, principal.getName())) {
            log.info("STOMP rate limit hit userId={} destination={}",
                    principal.getName(), accessor.getDestination());
        }

        messagingTemplate.convertAndSendToUser(
                principal.getName(),
                "/queue/errors",
                ApiResponse.error(
                        ErrorCode.TOO_MANY_REQUESTS.getNumericCode(),
                        "Too many requests. Please slow down."
                )
        );

        // Trả null là bỏ riêng message này. Ném exception sẽ làm đóng kết nối của người chơi.
        return null;
    }
}
