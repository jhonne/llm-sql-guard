package io.github.jhonne.llmsqlguard.jdbc;

import java.util.List;
import java.util.Map;

/**
 * Rows returned by {@link GuardedExecutor}.
 *
 * @param columns   column labels in result order
 * @param rows      one map per row, keyed by column label, in column order
 * @param truncated true if the query had more rows than {@link ExecutorOptions#maxRows()}
 */
public record QueryResult(List<String> columns, List<Map<String, Object>> rows, boolean truncated) {

    public QueryResult {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }
}
