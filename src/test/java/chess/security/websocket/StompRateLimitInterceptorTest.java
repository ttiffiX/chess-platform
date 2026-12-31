package chess.security.websocket;

import chess.security.ratelimit.RateLimitService;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class StompRateLimitInterceptorTest {

    private final RateLimitService rateLimitService = mock(RateLimitService.class);
    private final SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
    private final MessageChannel channel = mock(MessageChannel.class);

    private final StompRateLimitInterceptor interceptor =
            new StompRateLimitInterceptor(rateLimitService, messagingTemplate);

    @Test
    void passesSendWhileUnderLimit() {
        when(rateLimitService.tryConsumeStompSend("user-a")).thenReturn(true);
        Message<byte[]> message = message(StompCommand.SEND);

        assertSame(message, interceptor.preSend(message, channel));
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    void dropsSendAndNotifiesUserWhenOverLimit() {
        when(rateLimitService.tryConsumeStompSend("user-a")).thenReturn(false);

        assertNull(interceptor.preSend(message(StompCommand.SEND), channel));
        verify(messagingTemplate).convertAndSendToUser(eq("user-a"), eq("/queue/errors"), any(Object.class));
    }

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
