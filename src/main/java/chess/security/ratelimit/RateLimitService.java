package chess.security.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Đếm token cho mọi luật, dùng chung cho WebSocket và HTTP.
 * Nơi gọi tự quyết định cách báo lỗi cho client.
 */
@Service
public class RateLimitService {

    private static final RateLimitProperties.Policy LOG_POLICY =
            new RateLimitProperties.Policy(1, 1, Duration.ofMinutes(1));

    /** Mỗi cặp (luật, client) có một xô. Client là userId hoặc IP. */
    private record Key(RateLimitRule rule, String client) {
    }

    private final RateLimitProperties properties;

    private final Cache<Key, Bucket> limitBuckets;
    private final Cache<Key, Bucket> logBuckets;   // chống ngập log

    public RateLimitService(RateLimitProperties properties) {
        this.properties = properties;
        this.limitBuckets = newCache(properties.cache());
        this.logBuckets = newCache(properties.cache());
    }

    /**
     * Lấy một token.
     *
     * @return {@link Duration#ZERO} nếu được đi tiếp, ngược lại là thời gian phải chờ
     */
    public Duration tryConsume(RateLimitRule rule, String client) {
        ConsumptionProbe probe = limitBuckets
                .get(new Key(rule, client), _ -> newBucket(properties.rules().get(rule)))
                .tryConsumeAndReturnRemaining(1);

        return probe.isConsumed() ? Duration.ZERO : Duration.ofNanos(probe.getNanosToWaitForRefill());
    }

    /**
     * Gọi khi một request bị chặn.
     *
     * @return {@code true} nếu lần này nên ghi log (mỗi client tối đa 1 lần mỗi phút)
     */
    public boolean shouldLog(RateLimitRule rule, String client) {
        return logBuckets
                .get(new Key(rule, client), _ -> newBucket(LOG_POLICY))
                .tryConsume(1);
    }

    // Xô không dùng tới sẽ bị xóa để không tốn bộ nhớ.
    private static Cache<Key, Bucket> newCache(RateLimitProperties.CacheSettings settings) {
        return Caffeine.newBuilder()
                .expireAfterAccess(settings.expireAfterAccess())
                .maximumSize(settings.maxSize())
                .build();
    }

    private static Bucket newBucket(RateLimitProperties.Policy policy) {
        return Bucket.builder()
                .addLimit(limit -> limit
                        .capacity(policy.capacity())
                        .refillGreedy(policy.refillTokens(), policy.refillPeriod()))
                .build();
    }
}
