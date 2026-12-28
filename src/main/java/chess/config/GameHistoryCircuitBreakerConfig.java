package chess.config;

import chess.common.utils.MongoFailures;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Slf4j
@Configuration
public class GameHistoryCircuitBreakerConfig {

    @Bean
    public CircuitBreaker gameHistoryCircuitBreaker(
            @Value("${app.game.mongo-circuit-open-duration:30s}") Duration openDuration
    ) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(5)
                .minimumNumberOfCalls(3)
                .failureRateThreshold(50)
                .waitDurationInOpenState(openDuration)
                .permittedNumberOfCallsInHalfOpenState(1)
                // Recovery bỏ lượt khi OPEN nên breaker phải tự chuyển sang HALF_OPEN.
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                // Lỗi dữ liệu không nói gì về sức khỏe MongoDB: không tính là lỗi hay thành công.
                .ignoreException(e -> !MongoFailures.isUnavailable(e))
                .build();

        CircuitBreaker circuitBreaker = CircuitBreaker.of("game-history-mongo", config);

        circuitBreaker.getEventPublisher().onStateTransition(event -> {
            var transition = event.getStateTransition();

            if (transition.getToState() == CircuitBreaker.State.OPEN) {
                log.warn("MongoDB circuit opened from={}", transition.getFromState());
            } else {
                log.info(
                        "MongoDB circuit changed from={} to={}",
                        transition.getFromState(),
                        transition.getToState()
                );
            }
        });

        return circuitBreaker;
    }
}
