package dev.ledgerly.shared.database;

import java.sql.SQLException;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Bounded waits for row locks. Without a bound, a statement that needs a row another transaction has locked waits for
 * as long as that transaction runs, and a stuck one would hold back every request behind it. With one, the statement
 * gives up after the timeout and the request answers 503 with {@code Retry-After}: nothing was written, so the client
 * may retry.
 */
public final class RowLocks {

    /** SQLSTATE that PostgreSQL raises when {@code lock_timeout} runs out. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private RowLocks() {}

    /**
     * Sets {@code lock_timeout} for the rest of the current transaction, then runs the statement that takes the locks.
     * Needs a transaction: outside one the setting would end with its own statement.
     *
     * @param what what is locked, for the message of the exception
     * @throws CannotAcquireLockException if a lock is still held by another transaction when the timeout runs out
     */
    public static <T> T lockWithin(JdbcClient jdbc, Duration timeout, String what, Supplier<T> statement) {
        jdbc.sql("SELECT set_config('lock_timeout', :timeout, true)")
                .param("timeout", timeout.toMillis() + "ms")
                .query(String.class)
                .single();
        try {
            return statement.get();
        } catch (UncategorizedSQLException e) {
            // Spring does not translate this PostgreSQL state into its lock exceptions.
            SQLException cause = e.getSQLException();
            if (cause != null && LOCK_NOT_AVAILABLE.equals(cause.getSQLState())) {
                throw new CannotAcquireLockException(what + " stayed locked for longer than " + timeout, e);
            }
            throw e;
        }
    }
}
