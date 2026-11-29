package io.github.jhonne.llmsqlguard.jdbc;

import java.time.Duration;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Database-side limits applied by {@link GuardedExecutor}.
 *
 * @param maxRows          rows returned at most; one extra row is read to tell whether the result was truncated
 * @param statementTimeout applied with {@code SET LOCAL statement_timeout}; the server cancels slower queries
 * @param fetchSize        rows fetched per round trip
 * @param searchPath       schema set with {@code SET LOCAL search_path} so unqualified names resolve where the
 *                         guard assumed they would; null leaves the session default
 */
public record ExecutorOptions(int maxRows, Duration statementTimeout, int fetchSize, String searchPath) {

    private static final Pattern SIMPLE_IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*");

    public ExecutorOptions {
        if (maxRows < 1) {
            throw new IllegalArgumentException("maxRows must be at least 1");
        }
        Objects.requireNonNull(statementTimeout, "statementTimeout");
        if (statementTimeout.isNegative() || statementTimeout.isZero()) {
            // statement_timeout = 0 means "no timeout" in PostgreSQL; never allow that by accident.
            throw new IllegalArgumentException("statementTimeout must be positive");
        }
        if (fetchSize < 1) {
            throw new IllegalArgumentException("fetchSize must be at least 1");
        }
        if (searchPath != null && !SIMPLE_IDENTIFIER.matcher(searchPath).matches()) {
            throw new IllegalArgumentException("searchPath must be a plain lower-case schema name: " + searchPath);
        }
    }

    /** 1000 rows, 5 seconds, fetch size 100, search_path {@code public}. */
    public static ExecutorOptions defaults() {
        return new ExecutorOptions(1000, Duration.ofSeconds(5), 100, "public");
    }

    public ExecutorOptions withMaxRows(int value) {
        return new ExecutorOptions(value, statementTimeout, fetchSize, searchPath);
    }

    public ExecutorOptions withStatementTimeout(Duration value) {
        return new ExecutorOptions(maxRows, value, fetchSize, searchPath);
    }

    public ExecutorOptions withFetchSize(int value) {
        return new ExecutorOptions(maxRows, statementTimeout, value, searchPath);
    }

    public ExecutorOptions withSearchPath(String value) {
        return new ExecutorOptions(maxRows, statementTimeout, fetchSize, value);
    }
}
