package chess.security.ratelimit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Cấu hình rate limit đọc từ {@code app.rate-limit}.
 * Sai hoặc thiếu giá trị thì ứng dụng dừng ngay lúc khởi động.
 */
@Validated
@ConfigurationProperties("app.rate-limit")
public record RateLimitProperties(
        @NotNull @Valid Policy stompSend
) {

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
