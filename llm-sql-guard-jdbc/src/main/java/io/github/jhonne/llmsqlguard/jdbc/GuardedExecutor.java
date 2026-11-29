package io.github.jhonne.llmsqlguard.jdbc;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.sql.DataSource;

import io.github.jhonne.llmsqlguard.GuardResult;
import io.github.jhonne.llmsqlguard.SqlValidator;

/**
 * Validates SQL with a {@link SqlValidator} and runs what it accepts, with database-side limits that
 * hold even if the validator is wrong:
 * <ol>
 *   <li>connection set read-only and the work done in a {@code READ ONLY} transaction that is always
 *       rolled back;</li>
 *   <li>{@code SET LOCAL statement_timeout}, so the server cancels slow queries;</li>
 *   <li>{@code SET LOCAL search_path}, so unqualified names resolve where the guard assumed;</li>
 *   <li>{@code setMaxRows} and fetch size, so the driver never reads more than the cap.</li>
 * </ol>
 * The last barrier is outside this class: connect with a database role that can only SELECT the
 * allowed tables.
 *
 * <p>SQL text is never logged above TRACE, because queries can contain personal data.
 */
public final class GuardedExecutor {

    private static final Logger LOG = System.getLogger(GuardedExecutor.class.getName());

    private final DataSource dataSource;
    private final SqlValidator validator;
    private final ExecutorOptions options;

    public GuardedExecutor(DataSource dataSource, SqlValidator validator, ExecutorOptions options) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.options = Objects.requireNonNull(options, "options");
    }

    public GuardedExecutor(DataSource dataSource, SqlValidator validator) {
        this(dataSource, validator, ExecutorOptions.defaults());
    }

    /** Runs a query that does not need a scope value. */
    public QueryResult execute(String sql) {
        return execute(sql, null);
    }

    /**
     * @throws QueryRejectedException  if the validator refuses the query (nothing reaches the database)
     * @throws QueryExecutionException if the database refuses or fails it
     */
    public QueryResult execute(String sql, Object scopeValue) {
        GuardResult result = validator.check(sql, scopeValue);
        if (result instanceof GuardResult.Rejected rejected) {
            LOG.log(Level.DEBUG, "Query rejected: {0}", rejected.code());
            throw new QueryRejectedException(rejected);
        }
        GuardResult.Accepted accepted = (GuardResult.Accepted) result;
        LOG.log(Level.TRACE, () -> "Running guarded SQL: " + accepted.sql());
        try {
            return run(accepted);
        } catch (SQLException e) {
            LOG.log(Level.DEBUG, "Guarded query failed with SQLState {0}", e.getSQLState());
            throw new QueryExecutionException(e);
        }
    }

    private QueryResult run(GuardResult.Accepted accepted) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            boolean readOnly = connection.isReadOnly();
            try {
                connection.setAutoCommit(false);
                connection.setReadOnly(true);
                applySessionLimits(connection);
                return query(connection, accepted);
            } finally {
                // Never commit: there is nothing to keep, and rollback also ends the SET LOCAL settings.
                connection.rollback();
                connection.setReadOnly(readOnly);
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    private void applySessionLimits(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET TRANSACTION READ ONLY");
            statement.execute("SET LOCAL statement_timeout = " + options.statementTimeout().toMillis());
            if (options.searchPath() != null) {
                // Validated as a plain identifier in ExecutorOptions.
                statement.execute("SET LOCAL search_path = " + options.searchPath());
            }
        }
    }

    private QueryResult query(Connection connection, GuardResult.Accepted accepted) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(accepted.sql())) {
            statement.setMaxRows(options.maxRows() + 1);
            statement.setFetchSize(Math.min(options.fetchSize(), options.maxRows() + 1));
            List<Object> parameters = accepted.parameters();
            for (int i = 0; i < parameters.size(); i++) {
                statement.setObject(i + 1, parameters.get(i));
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                return read(resultSet);
            }
        }
    }

    private QueryResult read(ResultSet resultSet) throws SQLException {
        ResultSetMetaData metaData = resultSet.getMetaData();
        List<String> columns = new ArrayList<>();
        for (int i = 1; i <= metaData.getColumnCount(); i++) {
            columns.add(metaData.getColumnLabel(i));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean truncated = false;
        while (resultSet.next()) {
            if (rows.size() == options.maxRows()) {
                truncated = true;
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= columns.size(); i++) {
                row.put(columns.get(i - 1), resultSet.getObject(i));
            }
            rows.add(row);
        }
        return new QueryResult(columns, rows, truncated);
    }
}
