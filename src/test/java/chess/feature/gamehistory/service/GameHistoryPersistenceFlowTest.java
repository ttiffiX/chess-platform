package chess.feature.gamehistory.service;

import chess.engine.model.Move;
import chess.engine.model.Position;
import chess.engine.model.piece.Color;
import chess.feature.game.event.GameFinishedEvent;
import chess.feature.game.model.TimeControl;
import chess.feature.game.session.GameSession;
import chess.feature.gamehistory.entity.GameHistory;
import chess.feature.gamehistory.event.GameHistoryListener;
import chess.feature.gamehistory.mapper.GameHistoryMapper;
import chess.feature.gamehistory.model.GameHistorySchema;
import chess.feature.gamehistory.repository.GameHistoryRepository;
import chess.feature.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = GameHistoryPersistenceFlowTest.TestConfig.class)
@DisplayName("Game history persistence flow")
class GameHistoryPersistenceFlowTest {

    private static final Duration ASYNC_TIMEOUT = Duration.ofSeconds(5);

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private GameHistoryRepository repository;

    @Autowired
    private GameHistoryPersister persister;

    @Autowired
    private GameHistoryService historyService;

    @Autowired
    private GameHistoryMapper mapper;

    @BeforeEach
    void setUp() {
        reset(repository);

        // Mock insert thành công và trả về document được insert.
        doAnswer(invocation -> invocation.getArgument(0))
                .when(repository).insert(any(GameHistory.class));

        assertEquals(
                0,
                persister.pendingCount(),
                "A previous test left retry work pending"
        );
    }

    // -------------------------------------------------------------------------
    // Async persistence
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("Should persist history asynchronously when game-finished event is published")
    void shouldPersistMappedHistoryAsynchronously() throws Exception {
        GameSession session = createFinishedSession();

        CountDownLatch insertStarted = new CountDownLatch(1);
        CountDownLatch allowInsertToFinish = new CountDownLatch(1);
        CountDownLatch insertFinished = new CountDownLatch(1);

        AtomicInteger insertAttempts = new AtomicInteger();

        doAnswer(invocation -> {
            insertAttempts.incrementAndGet();
            insertStarted.countDown();

            assertTrue(
                    allowInsertToFinish.await(
                            ASYNC_TIMEOUT.toMillis(),
                            TimeUnit.MILLISECONDS
                    ),
                    "Test did not release the repository insert operation in time"
            );

            insertFinished.countDown();

            return invocation.getArgument(0);
        }).when(repository).insert(any(GameHistory.class));

        try {
            // Publish event trên thread riêng để chứng minh listener
            // không phải chờ MongoDB insert hoàn tất.
            CompletableFuture<Void> publish = CompletableFuture.runAsync(
                    () -> eventPublisher.publishEvent(new GameFinishedEvent(session))
            );

            assertTrue(
                    insertStarted.await(
                            ASYNC_TIMEOUT.toMillis(),
                            TimeUnit.MILLISECONDS
                    )
            );

            // Listener phải hoàn thành dù MongoDB insert vẫn đang bị block.
            publish.get(1, TimeUnit.SECONDS);

        } finally {
            allowInsertToFinish.countDown();
        }

        assertTrue(
                insertFinished.await(
                        ASYNC_TIMEOUT.toMillis(),
                        TimeUnit.MILLISECONDS
                )
        );

        var captor = org.mockito.ArgumentCaptor.forClass(GameHistory.class);

        verify(repository, times(1)).insert(captor.capture());

        GameHistory saved = captor.getValue();

        assertEquals(session.getGameId(), saved.getGameId());
        assertEquals("white-player", saved.getWhitePlayerId());
        assertEquals("black-player", saved.getBlackPlayerId());
        assertEquals(
                List.of("white-player", "black-player"),
                saved.getPlayerIds()
        );

        assertEquals(
                session.getGame().getGameResult().status(),
                saved.getStatus()
        );

        assertEquals(Color.BLACK, saved.getWinner());
        assertEquals("e2e4", saved.getMoves());
        assertEquals(1, saved.getPlyCount());

        assertEquals(0L, saved.getBaseSeconds());
        assertEquals(0L, saved.getIncrementSeconds());

        assertNull(saved.getClocksMs());

        assertEquals(session.getCreatedAt(), saved.getStartedAt());
        assertEquals(session.getEndedAt(), saved.getEndedAt());

        assertEquals(
                GameHistorySchema.CURRENT_VERSION,
                saved.getSchemaVersion()
        );

        assertEquals(1, insertAttempts.get());
        assertEquals(0, persister.pendingCount());
    }

    // -------------------------------------------------------------------------
    // Duplicate event / idempotent insert
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("Should handle duplicate game-finished events without updating existing history")
    void shouldHandleDuplicateFinishedEventsIdempotently() {
        GameSession session = createFinishedSession();

        AtomicInteger insertCalls = new AtomicInteger();
        AtomicInteger lookupCalls = new AtomicInteger();

        AtomicReference<GameHistory> storedHistory = new AtomicReference<>();

        Object insertLock = new Object();

        DuplicateKeyException duplicateKey =
                new DuplicateKeyException("Duplicate game history ID");

        doAnswer(invocation -> {
            GameHistory incoming = invocation.getArgument(0);

            synchronized (insertLock) {
                int attempt = insertCalls.incrementAndGet();

                if (attempt == 1) {
                    // Giả lập MongoDB đã insert thành công.
                    storedHistory.set(incoming);
                    return incoming;
                }

                // Event thứ hai cố insert cùng gameId.
                throw duplicateKey;
            }
        }).when(repository).insert(any(GameHistory.class));

        when(repository.findById(session.getGameId())).thenAnswer(_ -> {
            lookupCalls.incrementAndGet();
            return Optional.ofNullable(storedHistory.get());
        });

        // Cố tình publish hai lần cùng một event.
        eventPublisher.publishEvent(new GameFinishedEvent(session));
        eventPublisher.publishEvent(new GameFinishedEvent(session));

        // Chờ cả hai insert được thực thi và request thứ hai lookup document cũ.
        await().atMost(ASYNC_TIMEOUT).untilAsserted(() -> {
            assertEquals(2, insertCalls.get());
            assertEquals(1, lookupCalls.get());
        });

        verify(repository, times(2)).insert(any(GameHistory.class));
        verify(repository, times(1)).findById(session.getGameId());

        assertNotNull(storedHistory.get());
        assertEquals(session.getGameId(), storedHistory.get().getGameId());
        assertEquals("e2e4", storedHistory.get().getMoves());

        assertEquals(0, persister.pendingCount());
    }

    // -------------------------------------------------------------------------
    // Retry
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("Should retry a transient repository failure and eventually persist history")
    void shouldRetryTransientFailureAndEventuallyPersist() {
        GameSession session = createFinishedSession();

        AtomicInteger insertAttempts = new AtomicInteger();
        CountDownLatch retrySucceeded = new CountDownLatch(1);

        doAnswer(invocation -> {
            int attempt = insertAttempts.incrementAndGet();

            if (attempt == 1) {
                throw new RuntimeException("Temporary database failure");
            }

            retrySucceeded.countDown();

            return invocation.getArgument(0);
        }).when(repository).insert(any(GameHistory.class));

        eventPublisher.publishEvent(new GameFinishedEvent(session));

        // Chờ lần insert đầu thất bại và retry được đưa vào retryMap.
        await().atMost(ASYNC_TIMEOUT).untilAsserted(() -> {
            assertEquals(1, insertAttempts.get());
            assertEquals(1, persister.pendingCount());
        });

        // Chưa có scheduler trong test nên chủ động gọi retryDue().
        await()
                .pollInterval(Duration.ofMillis(50))
                .atMost(Duration.ofSeconds(6))
                .until(() -> {
                    persister.retryDue();
                    return retrySucceeded.getCount() == 0;
                });

        // Đợi Persister xóa retry context sau khi thành công.
        await().atMost(ASYNC_TIMEOUT)
                .until(() -> persister.pendingCount() == 0);

        assertEquals(2, insertAttempts.get());

        verify(repository, times(2)).insert(any(GameHistory.class));
    }

    // -------------------------------------------------------------------------
    // Permanent failure
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("Should not retry a permanent repository failure")
    void shouldNotRetryPermanentRepositoryFailure() {
        GameSession session = createFinishedSession();

        AtomicInteger insertAttempts = new AtomicInteger();

        doAnswer(_ -> {
            insertAttempts.incrementAndGet();

            throw new IllegalArgumentException("Invalid history document");
        }).when(repository).insert(any(GameHistory.class));

        eventPublisher.publishEvent(new GameFinishedEvent(session));

        // Chờ worker thực sự thực hiện insert.
        await().atMost(ASYNC_TIMEOUT)
                .until(() -> insertAttempts.get() == 1);

        verify(repository, times(1)).insert(any(GameHistory.class));

        // Permanent failure không được đưa vào retryMap.
        assertEquals(0, persister.pendingCount());
    }

    // -------------------------------------------------------------------------
    // Duplicate key handling in GameHistoryService
    // -------------------------------------------------------------------------

    @Test
    @DisplayName("Should treat duplicate key as success when existing history is identical")
    void shouldTreatIdenticalDuplicateHistoryAsSuccess() {
        GameHistory history = mapper.toHistory(createFinishedSession());

        doThrow(new DuplicateKeyException("Duplicate game history ID"))
                .when(repository).insert(any(GameHistory.class));

        when(repository.findById(history.getGameId()))
                .thenReturn(Optional.of(history));

        assertDoesNotThrow(
                () -> historyService.saveGameHistory(history)
        );

        verify(repository, times(1)).insert(history);
        verify(repository, times(1)).findById(history.getGameId());
    }

    @Test
    @DisplayName("Should reject duplicate key when existing history has different content")
    void shouldRejectDuplicateHistoryWithDifferentContent() {
        GameHistory existing = mapper.toHistory(createFinishedSession());

        // Cùng gameId nhưng nội dung moves khác nhau.
        GameHistory incoming = existing.toBuilder()
                .moves("d2d4")
                .build();

        doThrow(new DuplicateKeyException("Duplicate game history ID"))
                .when(repository).insert(any(GameHistory.class));

        when(repository.findById(incoming.getGameId()))
                .thenReturn(Optional.of(existing));

        assertThrows(
                DuplicateKeyException.class,
                () -> historyService.saveGameHistory(incoming)
        );

        verify(repository, times(1)).insert(incoming);
        verify(repository, times(1)).findById(incoming.getGameId());
    }

    @Test
    @DisplayName("Should propagate duplicate key when existing document cannot be found")
    void shouldPropagateDuplicateKeyWhenExistingHistoryNotFound() {
        GameHistory history = mapper.toHistory(createFinishedSession());

        doThrow(new DuplicateKeyException("Duplicate game history ID"))
                .when(repository).insert(any(GameHistory.class));

        when(repository.findById(history.getGameId()))
                .thenReturn(Optional.empty());

        assertThrows(
                DuplicateKeyException.class,
                () -> historyService.saveGameHistory(history)
        );

        verify(repository, times(1)).insert(history);
        verify(repository, times(1)).findById(history.getGameId());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private GameSession createFinishedSession() {
        GameSession session = new GameSession(
                TimeControl.untimed(),
                "white-player",
                "black-player"
        );

        Move firstMove = new Move(
                new Position('e', 2),
                new Position('e', 4)
        );

        assertTrue(session.getGame().move(firstMove).valid());

        session.addHistory(firstMove.toUCI());

        // End the game through resignation.
        assertTrue(session.getGame().resign(Color.WHITE));
        assertTrue(session.finalizeGameIfOver(Instant.now()));

        return session;
    }

    @Configuration(proxyBeanMethods = false)
    static class TestConfig {

        @Bean
        GameHistoryRepository gameHistoryRepository() {
            return mock(GameHistoryRepository.class);
        }

        @Bean
        GameHistoryMapper gameHistoryMapper() {
            return new GameHistoryMapper();
        }

        @Bean
        UserService userService() {
            return mock(UserService.class);
        }

        @Bean
        GameHistoryService gameHistoryService(
                GameHistoryRepository repository,
                GameHistoryMapper mapper,
                UserService userService
        ) {
            return new GameHistoryService(repository, mapper, userService);
        }

        @Bean
        GameHistoryPersister gameHistoryPersister(GameHistoryService service) {
            return new GameHistoryPersister(service);
        }

        @Bean
        GameHistoryBackupWorker gameHistoryBackupWorker() {
            return mock(GameHistoryBackupWorker.class);
        }

        @Bean
        GameHistoryListener gameHistoryListener(
                GameHistoryMapper mapper,
                GameHistoryBackupWorker backupWorker,
                GameHistoryPersister persister
        ) {
            return new GameHistoryListener(mapper, persister, backupWorker);
        }
    }
}