package chess.security.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static chess.security.ratelimit.RateLimitRule.API;
import static chess.security.ratelimit.RateLimitRule.STOMP_SEND;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm tra việc đếm token của {@link RateLimitService}.
 * Dùng service thật, không cần Spring.
 */
class RateLimitServiceTest {

    // Xô 3 token, mỗi giờ mới nạp 1. Nạp rất chậm để xô không kịp hồi trong lúc test chạy.
    private static final RateLimitProperties.Policy POLICY =
            new RateLimitProperties.Policy(3, 1, Duration.ofHours(1));

    private static final RateLimitProperties.CacheSettings CACHE =
            new RateLimitProperties.CacheSettings(Duration.ofHours(5), 100);

    // Properties bắt buộc có đủ mọi luật, nên gán cùng một POLICY cho tất cả.
    private final RateLimitService service = new RateLimitService(new RateLimitProperties(
            CACHE,
            Arrays.stream(RateLimitRule.values())
                    .collect(Collectors.toMap(Function.identity(), _ -> POLICY))
    ));

    // Hết token thì request tiếp theo bị chặn (thời gian chờ khác 0).
    @Test
    void rejectsOnceBucketIsEmpty() {
        drain(STOMP_SEND, "user-a");

        assertFalse(service.tryConsume(STOMP_SEND, "user-a").isZero());
    }

    // Một user spam không ảnh hưởng user khác, và luật này không ăn token của luật kia.
    @Test
    void eachClientAndRuleHasOwnBucket() {
        drain(STOMP_SEND, "user-a");

        assertTrue(service.tryConsume(STOMP_SEND, "user-b").isZero());
        assertTrue(service.tryConsume(API, "user-a").isZero());
    }

    // Lần chặn đầu được ghi log, các lần sau trong cùng phút thì không.
    @Test
    void logsOnlyOncePerMinute() {
        assertTrue(service.shouldLog(STOMP_SEND, "user-a"));
        assertFalse(service.shouldLog(STOMP_SEND, "user-a"));
    }

    // Thiếu cấu hình của một luật thì phải lỗi ngay, không đợi tới lúc có request.
    @Test
    void failsWhenARuleHasNoConfig() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new RateLimitProperties(CACHE, Map.of(STOMP_SEND, POLICY))
        );
    }

    // Lấy hết 3 token, cả 3 lần đều phải được đi.
    private void drain(RateLimitRule rule, String client) {
        for (int i = 0; i < 3; i++) {
            assertTrue(service.tryConsume(rule, client).isZero());
        }
    }
}
