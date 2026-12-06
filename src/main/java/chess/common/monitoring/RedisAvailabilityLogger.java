package chess.common.monitoring;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
public class RedisAvailabilityLogger {

    // Giả định Redis đang hoạt động khi ứng dụng khởi động.
    private final AtomicBoolean available = new AtomicBoolean(true);

    public void onUnavailable(String source, Throwable cause) {
        if (available.compareAndSet(true, false)) {
            log.warn(
                    "Redis became unavailable source={} cause={}",
                    source,
                    cause.getClass().getSimpleName()
            );
        }
    }

    public void onAvailable(String source) {
        if (available.compareAndSet(false, true)) {
            log.info(
                    "Redis connection recovered source={}",
                    source
            );
        }
    }
}