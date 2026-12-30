package chess.exception;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.feature.analysis.controller.GameAnalysisController;
import chess.feature.analysis.service.GameAnalysisService;
import chess.feature.gamehistory.controller.GameHistoryController;
import chess.feature.gamehistory.service.GameHistoryService;
import chess.feature.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Lỗi do client gửi sai không được trả về 500")
class ClientErrorStatusTest {

    private static final String START_FEN =
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        GameHistoryService historyService = mock(GameHistoryService.class);

        mockMvc = MockMvcBuilders
                .standaloneSetup(
                        new GameAnalysisController(
                                new GameAnalysisService(historyService, mock(UserService.class))),
                        new GameHistoryController(historyService))
                .setControllerAdvice(new GlobalExceptionHandler(mock(RedisAvailabilityLogger.class)))
                .build();
    }

    @Test
    @DisplayName("Ô đi trùng ô đến -> 400")
    void sameSquareMoveIsBadRequest() throws Exception {
        String body = """
                {"fen": "%s", "move": {"from": "e2", "to": "e2"}}
                """.formatted(START_FEN);

        mockMvc.perform(post("/api/games/analysis/move")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("page không phải số -> 400")
    void nonNumericPageIsBadRequest() throws Exception {
        mockMvc.perform(get("/api/game-histories")
                        .param("page", "abc")
                        .principal(() -> "user-1"))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("Body sai -> 400")
    @ValueSource(strings = {
            // JSON hỏng
            "{\"fen\": ",
            // Thiếu trường bắt buộc
            "{}",
            // Ô cờ không tồn tại
            "{\"fen\": \"8/8/8/8/8/8/8/8 w - - 0 1\", \"move\": {\"from\": \"z9\", \"to\": \"e4\"}}",
            // Enum không tồn tại
            "{\"fen\": \"x\", \"move\": {\"from\": \"e2\", \"to\": \"e4\", \"promotionType\": \"DRAGON\"}}",
            // FEN sai
            "{\"fen\": \"abc\", \"move\": {\"from\": \"e2\", \"to\": \"e4\"}}"
    })
    void invalidBodyIsBadRequest(String body) throws Exception {
        mockMvc.perform(post("/api/games/analysis/move")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Sai HTTP method -> 405")
    void wrongMethodIsRejected() throws Exception {
        mockMvc.perform(delete("/api/game-histories"))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    @DisplayName("Content-Type không hỗ trợ -> 415")
    void unsupportedContentTypeIsRejected() throws Exception {
        mockMvc.perform(post("/api/games/analysis/move")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("e2e4"))
                .andExpect(status().isUnsupportedMediaType());
    }
}
