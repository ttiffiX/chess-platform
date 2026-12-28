package chess.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mapping.MappingException;

import java.time.Duration;

import static io.github.resilience4j.circuitbreaker.CircuitBreaker.State.*;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

class GameHistoryCircuitBreakerConfigTest {

    private final CircuitBreaker circuitBreaker = create(Duration.ofSeconds(30));

    @Test
    void shouldOpenAfterThreeInfrastructureErrors() {
        fail(circuitBreaker, new DataAccessResourceFailureException("MongoDB down"), 2);
        assertEquals(CLOSED, circuitBreaker.getState());

        fail(circuitBreaker, new DataAccessResourceFailureException("MongoDB down"), 1);
        assertEquals(OPEN, circuitBreaker.getState());
    }

    @Test
    void shouldStayClosedOnDataErrors() {
        fail(circuitBreaker, new MappingException("Cannot map"), 10);

        assertEquals(CLOSED, circuitBreaker.getState());
        assertEquals(0, circuitBreaker.getMetrics().getNumberOfBufferedCalls());
    }

    @Test
    void dataErrorInHalfOpenShouldNotCloseNorConsumeProbe() {
        circuitBreaker.transitionToOpenState();
        circuitBreaker.transitionToHalfOpenState();

        fail(circuitBreaker, new MappingException("Cannot map"), 1);

        assertEquals(HALF_OPEN, circuitBreaker.getState());
        assertTrue(circuitBreaker.tryAcquirePermission());
    }

    @Test
    void successfulProbeShouldClose() {
        circuitBreaker.transitionToOpenState();
        circuitBreaker.transitionToHalfOpenState();

        circuitBreaker.executeRunnable(() -> {
        });

        assertEquals(CLOSED, circuitBreaker.getState());
    }

    @Test
    void shouldMoveToHalfOpenWithoutAnyCall() {
        CircuitBreaker shortOpen = create(Duration.ofMillis(100));
        shortOpen.transitionToOpenState();

        await().atMost(Duration.ofSeconds(3))
                .until(() -> shortOpen.getState() == HALF_OPEN);
    }

    private static CircuitBreaker create(Duration openDuration) {
        return new GameHistoryCircuitBreakerConfig().gameHistoryCircuitBreaker(openDuration);
    }

    private static void fail(CircuitBreaker breaker, RuntimeException error, int times) {
        for (int i = 0; i < times; i++) {
            assertThrows(RuntimeException.class, () -> breaker.executeRunnable(() -> {
                throw error;
            }));
        }
    }
}
