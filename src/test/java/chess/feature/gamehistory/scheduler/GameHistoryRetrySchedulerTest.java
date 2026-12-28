package chess.feature.gamehistory.scheduler;

import chess.common.monitoring.RedisAvailabilityLogger;
import chess.feature.gamehistory.service.GameHistoryBackupService;
import chess.feature.gamehistory.service.GameHistoryPersister;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameHistoryRetrySchedulerTest {

    @Mock
    private GameHistoryPersister persister;

    @Mock
    private GameHistoryBackupService backupService;

    @Mock
    private RedisAvailabilityLogger redisAvailabilityLogger;

    @InjectMocks
    private GameHistoryRetryScheduler scheduler;

    @Test
    void recover_ShouldNotScanRedisWhileCircuitIsOpen() {
        when(persister.isMongoCircuitOpen()).thenReturn(true);

        scheduler.recoverFromRedis();

        verifyNoInteractions(backupService);
    }

    @Test
    void recover_ShouldScanRedisWhileCircuitAllowsCalls() {
        when(persister.isMongoCircuitOpen()).thenReturn(false);

        scheduler.recoverFromRedis();

        verify(backupService).findBackupGameIds();
    }
}
