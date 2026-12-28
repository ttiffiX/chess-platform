package chess.common.utils;

import com.mongodb.MongoConnectionPoolClearedException;
import com.mongodb.MongoInterruptedException;
import com.mongodb.MongoNodeIsRecoveringException;
import com.mongodb.MongoNotPrimaryException;
import com.mongodb.MongoSecurityException;
import com.mongodb.MongoServerUnavailableException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PermissionDeniedDataAccessException;

/**
 * Định nghĩa chung "MongoDB đang sập" cho persister và circuit breaker.
 */
public final class MongoFailures {

    private MongoFailures() {
    }

    // Lỗi hạ tầng: dữ liệu không sai, chờ MongoDB là lưu được.
    public static boolean isUnavailable(Throwable e) {
        return isInfrastructureError(e) || isInfrastructureError(e.getCause());
    }

    private static boolean isInfrastructureError(Throwable e) {
        return e instanceof DataAccessResourceFailureException   // socket, timeout, không tìm thấy server
                || e instanceof PermissionDeniedDataAccessException
                || e instanceof MongoSecurityException
                || e instanceof MongoNotPrimaryException
                || e instanceof MongoNodeIsRecoveringException
                || e instanceof MongoConnectionPoolClearedException
                || e instanceof MongoServerUnavailableException
                || e instanceof MongoInterruptedException;
    }
}
