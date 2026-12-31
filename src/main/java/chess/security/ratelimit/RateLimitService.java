package chess.security.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class RateLimitService {

    private final RateLimitProperties.Policy stompSendPolicy;

    // send: giới hạn message. log: mỗi user chỉ được ghi log bị chặn 1 lần mỗi phút.
    private record UserBuckets(Bucket send, Bucket log) {
    }

    // Xô không dùng tới sẽ bị xóa để không tốn bộ nhớ.
    // Thời gian giữ phải dài hơn thời gian nạp đầy xô, nếu không user được xô mới quá sớm.
    private final Cache<String, UserBuckets> stompSendBuckets = Caffeine.newBuilder()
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
        return bucketsOf(userId).send().tryConsume(1);
    }

    /**
     * Gọi khi một message bị chặn.
     *
     * @return {@code true} nếu lần này nên ghi log, để người spam không làm ngập log
     */
    public boolean shouldLogRejection(String userId) {
        return bucketsOf(userId).log().tryConsume(1);
    }

    private UserBuckets bucketsOf(String userId) {
        return stompSendBuckets.get(userId, _ -> new UserBuckets(
                newBucket(stompSendPolicy),
                newBucket(new RateLimitProperties.Policy(1, 1, Duration.ofMinutes(1)))
        ));
    }

    private static Bucket newBucket(RateLimitProperties.Policy policy) {
        return Bucket.builder()
                .addLimit(limit -> limit
                        .capacity(policy.capacity())
                        .refillGreedy(policy.refillTokens(), policy.refillPeriod()))
                .build();
    }
}
