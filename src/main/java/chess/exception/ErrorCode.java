package chess.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ErrorCode {
    // Gameplay Errors (Dải 1000)
    INVALID_MOVE(1001, HttpStatus.BAD_REQUEST),

    // Room / Matchmaking Errors (Dải 2000)
    ROOM_NOT_FOUND(2001, HttpStatus.NOT_FOUND),
    ROOM_FULL(2002, HttpStatus.CONFLICT),
    ALREADY_IN_GAME(2005, HttpStatus.CONFLICT),
    ALREADY_IN_QUEUE(2006, HttpStatus.CONFLICT),
    // Game Session / Clock Errors
    INVALID_CLOCK_STATE(2003, HttpStatus.CONFLICT),
    PLAYER_NOT_IN_GAME(2004, HttpStatus.FORBIDDEN),

    // Input / Auth Errors (Dải 4000)
    INVALID_INPUT(4000, HttpStatus.BAD_REQUEST),
    UNAUTHORIZED(4001, HttpStatus.UNAUTHORIZED),
    REFRESH_TOKEN_MISSING(4002, HttpStatus.UNAUTHORIZED),
    REFRESH_TOKEN_INVALID(4003, HttpStatus.UNAUTHORIZED),
    ENDPOINT_NOT_FOUND(4004, HttpStatus.NOT_FOUND),
    METHOD_NOT_ALLOWED(4005, HttpStatus.METHOD_NOT_ALLOWED),
    USER_NOT_FOUND(4006, HttpStatus.NOT_FOUND),
    GAME_NOT_FOUND(4007, HttpStatus.NOT_FOUND),
    UNSUPPORTED_MEDIA_TYPE(4008, HttpStatus.UNSUPPORTED_MEDIA_TYPE),
    TOO_MANY_REQUESTS(4029, HttpStatus.TOO_MANY_REQUESTS),

    // System Errors (Dải 5000)
    INTERNAL_SERVER_ERROR(5000, HttpStatus.INTERNAL_SERVER_ERROR),
    SERVICE_UNAVAILABLE(5003, HttpStatus.SERVICE_UNAVAILABLE);

    private final int numericCode;
    private final HttpStatus httpStatus;
}