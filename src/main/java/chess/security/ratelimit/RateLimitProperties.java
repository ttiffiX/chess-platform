package chess.security.ratelimit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.Map;

/**
 * Cấu hình rate limit đọc từ {@code app.rate-limit}.
 * Sai hoặc thiếu giá trị thì ứng dụng dừng ngay lúc khởi động.
 */
@Validated
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(
        @NotNull @Valid CacheSettings cache,
        @NotNull Map<RateLimitRule, @Valid Policy> rules
) {
    public RateLimitProperties {
        for (RateLimitRule rule : RateLimitRule.values()) {
            if (rules == null || !rules.containsKey(rule)) {
                throw new IllegalArgumentException("Missing rate limit config for rule " + rule);
            }
        }
    }

    /**
     * @param expireAfterAccess xô không được dùng trong khoảng này thì bị xóa
     * @param maxSize           số xô tối đa được giữ cùng lúc
     */
    public record CacheSettings(
            @NotNull Duration expireAfterAccess,
            @Min(1) long maxSize
    ) {
    }

    /**
     * Một token bucket: chứa tối đa {@code capacity} token,
     * mỗi {@code refillPeriod} nạp lại {@code refillTokens} token.
     */
    public record Policy(
            @Min(1) long capacity,
            @Min(1) long refillTokens,
            @NotNull Duration refillPeriod
    ) {
    }
}
