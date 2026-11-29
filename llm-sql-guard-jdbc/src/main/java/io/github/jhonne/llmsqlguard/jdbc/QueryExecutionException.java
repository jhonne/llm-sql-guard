package io.github.jhonne.llmsqlguard.jdbc;

import java.sql.SQLException;

/**
 * The database refused or failed the query. The message carries only the SQLState; the driver's
 * exception is kept as the cause, because its text can contain data from the query.
 */
public class QueryExecutionException extends RuntimeException {

    private final String sqlState;

    public QueryExecutionException(SQLException cause) {
        super("Query failed in the database (SQLState " + cause.getSQLState() + ")", cause);
        this.sqlState = cause.getSQLState();
    }

    /** For example {@code 25006} (write in read-only transaction), {@code 57014} (timeout), {@code 42501} (no privilege). */
    public String sqlState() {
        return sqlState;
    }
}
