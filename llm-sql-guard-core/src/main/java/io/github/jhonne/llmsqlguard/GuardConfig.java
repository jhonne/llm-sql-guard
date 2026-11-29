package io.github.jhonne.llmsqlguard;

import java.util.Map;
import java.util.Set;

/** Immutable, normalized configuration. Built by {@link SqlGuard.Builder}. */
record GuardConfig(
        Set<String> allowedTables,
        Map<String, Set<String>> allowedColumns,
        Map<String, String> scopedTables,
        FunctionMatcher blockedFunctions,
        String defaultSchema,
        int maxRows,
        int maxSqlLength) {
}
