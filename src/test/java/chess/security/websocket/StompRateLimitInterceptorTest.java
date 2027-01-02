package chess.security.websocket;

import chess.security.ratelimit.RateLimitRule;
import chess.security.ratelimit.RateLimitService;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Kiểm tra interceptor làm gì với message, không kiểm tra việc đếm token.
 * Service là mock (giả): mỗi test tự quy định nó trả "được đi" hay "phải chờ".
 */
class StompRateLimitInterceptorTest {

    private final RateLimitService rateLimitService = mock(RateLimitService.class);
    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final MessageChannel channel = mock(MessageChannel.class);

    private final StompRateLimitInterceptor interceptor =
            new StompRateLimitInterceptor(rateLimitService, messagingTemplate);

    // Còn token: message đi tiếp nguyên vẹn, không gửi lỗi nào cho user.
    @Test
    void passesSendWhileUnderLimit() {
        when(rateLimitService.tryConsume(RateLimitRule.STOMP_SEND, "user-a")).thenReturn(Duration.ZERO);
        Message<byte[]> message = message(StompCommand.SEND);

        assertSame(message, interceptor.preSend(message, channel));
        verifyNoInteractions(messagingTemplate);
    }

    // Hết token: bỏ message (trả null) và gửi lỗi vào /user/queue/errors.
    @Test
    void dropsSendAndNotifiesUserWhenOverLimit() {
        when(rateLimitService.tryConsume(RateLimitRule.STOMP_SEND, "user-a")).thenReturn(Duration.ofSeconds(1));

        assertNull(interceptor.preSend(message(StompCommand.SEND), channel));
        verify(messagingTemplate).convertAndSendToUser(eq("user-a"), eq("/queue/errors"), any(Object.class));
    }

    // SUBSCRIBE đi qua mà không hề hỏi tới service, tức là không tốn token.
    @Test
    void doesNotCountSubscribe() {
        Message<byte[]> message = message(StompCommand.SUBSCRIBE);

        assertSame(message, interceptor.preSend(message, channel));
        verifyNoInteractions(rateLimitService);
    }

    private static Message<byte[]> message(StompCommand command) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setUser(() -> "user-a");
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
