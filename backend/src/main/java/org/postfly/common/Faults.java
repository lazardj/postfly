package org.postfly.common;

import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

/**
 * Tells faults of the database apart from other faults, for the log.
 *
 * <p>The text of a database error can hold the values of the row that the statement was about: for
 * an attempt that includes what a destination answered, for a user the email address. So a database
 * fault is logged by its kind only, without its own words and without a stack trace, which would
 * repeat them.
 */
public final class Faults {

    private Faults() {}

    /** Whether the database failed, or the way to it. */
    public static boolean isOfTheDatabase(Throwable fault) {
        for (Throwable cause = fault; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException
                    || cause instanceof DataAccessException
                    || cause instanceof TransactionException
                    || cause instanceof PersistenceException) {
                return true;
            }
        }
        return false;
    }

    /**
     * The kind of fault and, if the database gave one, the SQL state: for example {@code
     * CannotCreateTransactionException, SQL state 08001}.
     */
    public static String kind(Throwable fault) {
        String kind = fault.getClass().getSimpleName();
        for (Throwable cause = fault; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return kind + ", SQL state " + sql.getSQLState();
            }
        }
        return kind;
    }
}
