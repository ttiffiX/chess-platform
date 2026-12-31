package chess.security.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class RateLimitService {

    private final RateLimitProperties.Policy stompSendPolicy;

    // Mỗi userId một xô. Xô không dùng tới sẽ bị xóa để không tốn bộ nhớ.
    // Thời gian giữ phải dài hơn thời gian nạp đầy xô, nếu không user được xô mới quá sớm.
    private final Cache<String, Bucket> stompSendBuckets = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(5))
            .maximumSize(10_000)
            .build();

    public RateLimitService(RateLimitProperties properties) {
        this.stompSendPolicy = properties.stompSend();
    }

    /**
     * Lấy một token trong xô của user.
     *
     * @return {@code false} nếu xô đã cạn, tức là user đang gửi quá nhanh
     */
    public boolean tryConsumeStompSend(String userId) {
        return stompSendBuckets
                .get(userId, _ -> newBucket(stompSendPolicy))
                .tryConsume(1);
    }

    private static Bucket newBucket(RateLimitProperties.Policy policy) {
        return Bucket.builder()
                .addLimit(limit -> limit
                        .capacity(policy.capacity())
                        .refillGreedy(policy.refillTokens(), policy.refillPeriod()))
                .build();
    }
}
