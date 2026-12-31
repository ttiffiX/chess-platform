package chess.config;

import chess.feature.game.service.GameService;
import chess.security.jwt.JwtService;
import chess.security.ratelimit.RateLimitConfig;
import chess.security.ratelimit.RateLimitService;
import chess.security.websocket.StompRateLimitInterceptor;
import chess.security.websocket.StompAuthenticationInterceptor;
import chess.security.websocket.StompAuthorizationInterceptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest(
        classes = WebSocketHeartbeatTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
class WebSocketHeartbeatTest {

    // Chỉ dựng phần WebSocket, không cần MongoDB hay Redis.
    @SpringBootConfiguration
    @ImportAutoConfiguration({
            TomcatServletWebServerAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class
    })
    @Import({
            WebSocketConfig.class,
            StompAuthenticationInterceptor.class,
            StompAuthorizationInterceptor.class,
            StompRateLimitInterceptor.class,
            RateLimitService.class,
            RateLimitConfig.class
    })
    static class TestApplication {
    }

    @LocalServerPort
    private int port;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private GameService gameService;

    @Test
    @DisplayName("CONNECTED trả về heartbeat 10 giây cho cả hai chiều")
    void connectedFrameAdvertisesHeartbeat() throws Exception {
        when(jwtService.validateAccessToken("token")).thenReturn(true);
        when(jwtService.getUserIdFromToken("token")).thenReturn("user-1");
        when(jwtService.getRoleFromToken("token")).thenReturn("ROLE_USER");

        BlockingQueue<String> frames = new LinkedBlockingQueue<>();

        TextWebSocketHandler handler = new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                frames.add(message.getPayload());
            }
        };

        // "/websocket" là transport WebSocket thuần của endpoint SockJS.
        try (WebSocketSession session = new StandardWebSocketClient()
                .execute(
                        handler,
                        new WebSocketHttpHeaders(),
                        URI.create("ws://localhost:" + port + "/ws-chess/websocket")
                )
                .get(5, TimeUnit.SECONDS)) {

            session.sendMessage(new TextMessage(
                    "CONNECT\naccept-version:1.2\nheart-beat:10000,10000\n"
                            + "Authorization:Bearer token\n\n\0"
            ));

            String connected = frames.poll(5, TimeUnit.SECONDS);

            assertNotNull(connected, "Server should reply with a CONNECTED frame");
            assertTrue(connected.startsWith("CONNECTED"), connected);
            assertTrue(connected.contains("heart-beat:10000,10000"), connected);
        }
    }
}
