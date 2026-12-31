package chess.config;

import chess.security.websocket.StompAuthenticationInterceptor;
import chess.security.websocket.StompAuthorizationInterceptor;
import chess.security.websocket.StompRateLimitInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

import java.util.List;


@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final StompAuthenticationInterceptor stompAuthenticationInterceptor;
    private final StompAuthorizationInterceptor stompAuthorizationInterceptor;
    private final StompRateLimitInterceptor stompRateLimitInterceptor;

    @Value("${app.cors.allowed-origins:http://localhost:5173}")
    private List<String> allowedOrigins;

    // Nhịp STOMP hai chiều (ms), phải khớp với cấu hình phía FE.
    // Server đóng phiên nếu khoảng 3 chu kỳ không nhận được gì từ client.
    private static final long HEARTBEAT_MS = 10_000;

    private TaskScheduler messageBrokerTaskScheduler;

    // @Lazy: scheduler này do chính cấu hình message broker tạo ra, inject thẳng sẽ bị vòng phụ thuộc.
    @Autowired
    public void setMessageBrokerTaskScheduler(
            @Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler taskScheduler
    ) {
        this.messageBrokerTaskScheduler = taskScheduler;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[]{HEARTBEAT_MS, HEARTBEAT_MS})
                .setTaskScheduler(messageBrokerTaskScheduler);
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws-chess")
                .setAllowedOrigins(allowedOrigins.toArray(String[]::new))
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(
                stompAuthenticationInterceptor,
                stompRateLimitInterceptor,
                stompAuthorizationInterceptor
        );
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration
                .setMessageSizeLimit(16 * 1024)       // khung STOMP gửi lên tối đa 16 KB
                .setSendBufferSizeLimit(256 * 1024)   // bộ đệm gửi xuống mỗi phiên
                .setSendTimeLimit(10_000)             // gửi một tin quá 10 giây thì coi là client chậm
                .setTimeToFirstMessage(30_000);       // phải gửi CONNECT trong 30 giây sau khi mở kết nối
    }

}
