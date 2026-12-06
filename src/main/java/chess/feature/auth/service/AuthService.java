package chess.feature.auth.service;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.common.utils.CookieUtils;
import chess.exception.AppException;
import chess.exception.ErrorCode;
import chess.feature.auth.dto.AuthResponse;
import chess.feature.auth.dto.TokenRefreshResult;
import chess.feature.user.entity.User;
import chess.feature.user.service.UserService;
import chess.security.jwt.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final UserService userService;
    private final CookieUtils cookieUtils;
    private final RedisAvailabilityLogger redisAvailabilityLogger;

    public TokenRefreshResult refreshToken(String refreshToken) {
        // 1. Validate sự tồn tại & tính hợp lệ của JWT Cookie
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new AppException(ErrorCode.REFRESH_TOKEN_MISSING, "Missing refresh token cookie");
        }

        if (!jwtService.validateRefreshToken(refreshToken)) {
            throw new AppException(ErrorCode.REFRESH_TOKEN_INVALID, "Invalid or expired refresh token format");
        }

        // 2. Lấy userId trực tiếp từ Claims của Refresh Token (JWT)
        String userId = jwtService.getUserIdFromToken(refreshToken);

        // 3. Lấy thông tin User từ MongoDB
        User user = userService.findById(userId).orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED, "User not found"));
        if (user.isBanned()) {
            try {
                refreshTokenService.delete(userId);
                redisAvailabilityLogger.onAvailable("auth-revoke");
            } catch (RedisConnectionFailureException | QueryTimeoutException e) {
                redisAvailabilityLogger.onUnavailable("auth-revoke", e);
            }
            throw new AppException(ErrorCode.UNAUTHORIZED, "User is banned");
        }

        // 4. Tạo Access Token mới.
        String newAccessToken = jwtService.generateAccessToken(
                user.getId(),
                user.getEmail(),
                user.getRole().name()
        );

        Duration refreshTokenTtl = jwtService.getRefreshTokenTtl();

        // Null nghĩa là giữ nguyên Refresh Token cookie hiện tại.
        ResponseCookie refreshTokenCookie = null;

        try {
            // 5. Kiểm tra Refresh Token trong Redis.
            if (!refreshTokenService.matches(userId, refreshToken)) {
                throw new AppException(
                        ErrorCode.REFRESH_TOKEN_INVALID,
                        "Refresh token is expired or revoked"
                );
            }

            // 6. Rotation bình thường.
            String newRefreshToken = jwtService.generateRefreshToken(userId);

            refreshTokenService.save(
                    userId,
                    newRefreshToken,
                    refreshTokenTtl
            );

            redisAvailabilityLogger.onAvailable("auth-refresh");

            refreshTokenCookie = cookieUtils.createRefreshTokenCookie(
                    newRefreshToken,
                    refreshTokenTtl
            );

        } catch (RedisConnectionFailureException | QueryTimeoutException ex) {

            // 7. Redis unavailable:
            // Vẫn cấp Access Token, không thay đổi Refresh Token cookie.
            redisAvailabilityLogger.onUnavailable("auth-refresh", ex);
        }

        // 8. Trả AuthResponse.
        AuthResponse authResponse = AuthResponse.builder()
                .accessToken(newAccessToken)
                .tokenType("Bearer")
                .userInfo(AuthResponse.UserInfo.builder()
                        .id(user.getId())
                        .email(user.getEmail())
                        .name(user.getName())
                        .picture(user.getAvatarUrl())
                        .role(user.getRole().name())
                        .build())
                .build();

        return TokenRefreshResult.builder()
                .authResponse(authResponse)
                .refreshTokenCookie(refreshTokenCookie)
                .build();
    }

    public ResponseCookie logout(String refreshToken) {
        // 1. Nếu có refreshToken, giải mã lấy userId để xóa token trong Redis
        if (refreshToken != null && !refreshToken.isBlank()) {
            if (jwtService.validateRefreshToken(refreshToken)) {
                String userId = jwtService.getUserIdFromToken(refreshToken);
                try {
                    refreshTokenService.delete(userId);
                    redisAvailabilityLogger.onAvailable("auth-revoke");
                } catch (RedisConnectionFailureException | QueryTimeoutException e) {
                    redisAvailabilityLogger.onUnavailable("auth-revoke", e);
                }
            }
        }

        // 2. Trả về ResponseCookie rỗng để trình duyệt tiêu hủy Cookie ngay lập tức
        return cookieUtils.deleteRefreshTokenCookie();
    }
}