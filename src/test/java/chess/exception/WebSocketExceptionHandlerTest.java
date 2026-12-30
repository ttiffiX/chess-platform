package chess.exception;

import chess.common.dto.ApiResponse;
import chess.feature.game.dto.request.MoveRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.MethodParameter;
import org.springframework.messaging.Message;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.support.AnnotationExceptionHandlerMethodResolver;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.validation.BeanPropertyBindingResult;

import java.lang.reflect.Method;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Mỗi loại lỗi qua WebSocket phải trả đúng mã lỗi")
class WebSocketExceptionHandlerTest {

    private final WebSocketExceptionHandler handler = new WebSocketExceptionHandler();

    @ParameterizedTest(name = "{0}")
    @MethodSource("errors")
    void mapsExceptionToErrorCode(String name, Exception exception, ErrorCode expected) throws Exception {
        // Chọn handler theo đúng cách Spring chọn khi một @MessageMapping ném lỗi.
        Method method = new AnnotationExceptionHandlerMethodResolver(WebSocketExceptionHandler.class)
                .resolveMethod(exception);
        assertNotNull(method);

        ApiResponse<?> response = (ApiResponse<?>) method.invoke(handler, exception);

        assertEquals(expected.getNumericCode(), response.errorCode());
    }

    static Stream<Arguments> errors() throws NoSuchMethodException {
        Message<String> message = MessageBuilder.withPayload("{}").build();
        MoveRequest request = new MoveRequest("z9", "e4", null);
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(request, "moveRequest");
        bindingResult.rejectValue("from", "Pattern", "From position must be a valid chess position");
        MethodParameter parameter = new MethodParameter(
                WebSocketExceptionHandlerTest.class.getDeclaredMethod("target", MoveRequest.class), 0);

        return Stream.of(
                Arguments.of("Lỗi nghiệp vụ",
                        new AppException(ErrorCode.INVALID_MOVE, "bad move"), ErrorCode.INVALID_MOVE),
                Arguments.of("Payload không qua được @Valid",
                        new MethodArgumentNotValidException(message, parameter, bindingResult),
                        ErrorCode.INVALID_INPUT),
                Arguments.of("Payload không đọc được",
                        new MessageConversionException("broken"), ErrorCode.INVALID_INPUT),
                Arguments.of("Lỗi không lường trước",
                        new IllegalStateException("boom"), ErrorCode.INTERNAL_SERVER_ERROR)
        );
    }

    @SuppressWarnings("unused")
    private void target(MoveRequest request) {
    }
}
