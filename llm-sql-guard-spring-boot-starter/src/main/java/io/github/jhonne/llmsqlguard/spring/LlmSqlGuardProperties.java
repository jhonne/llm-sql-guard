package io.github.jhonne.llmsqlguard.spring;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings under {@code llm-sql-guard.*}. */
@ConfigurationProperties(prefix = "llm-sql-guard")
public class LlmSqlGuardProperties {

    /** Tables or views the query may read, as "table" or "schema.table". Empty means none. */
    private List<String> allowedTables = new ArrayList<>();

    /** Tables that always get "scope-column = ?" added. They are allowed automatically. */
    private List<String> scopedTables = new ArrayList<>();

    /** Column used by the scope filter. */
    private String scopeColumn = "tenant_id";

    /** Optional column allowlist per table. Tables without an entry allow every column. */
    private Map<String, List<String>> allowedColumns = new LinkedHashMap<>();

    /** Functions to block on top of the PostgreSQL defaults. A trailing * matches a prefix. */
    private List<String> blockedFunctions = new ArrayList<>();

    /** Rows returned at most. The guard writes LIMIT max-rows + 1 so the executor can report truncation. */
    private int maxRows = 1000;

    /** Server-side timeout for each query (SET LOCAL statement_timeout). */
    private Duration statementTimeout = Duration.ofSeconds(5);

    /** Rows fetched per round trip. */
    private int fetchSize = 100;

    /** Schema for unqualified table names, also set as search_path for each query. */
    private String defaultSchema = "public";

    /** Longer SQL is rejected before parsing. */
    private int maxSqlLength = 20_000;

    public List<String> getAllowedTables() {
        return allowedTables;
    }

    public void setAllowedTables(List<String> allowedTables) {
        this.allowedTables = allowedTables;
    }

    public List<String> getScopedTables() {
        return scopedTables;
    }

    public void setScopedTables(List<String> scopedTables) {
        this.scopedTables = scopedTables;
    }

    public String getScopeColumn() {
        return scopeColumn;
    }

    public void setScopeColumn(String scopeColumn) {
        this.scopeColumn = scopeColumn;
    }

    public Map<String, List<String>> getAllowedColumns() {
        return allowedColumns;
    }

    public void setAllowedColumns(Map<String, List<String>> allowedColumns) {
        this.allowedColumns = allowedColumns;
    }

    public List<String> getBlockedFunctions() {
        return blockedFunctions;
    }

    public void setBlockedFunctions(List<String> blockedFunctions) {
        this.blockedFunctions = blockedFunctions;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        this.maxRows = maxRows;
    }

    public Duration getStatementTimeout() {
        return statementTimeout;
    }

    public void setStatementTimeout(Duration statementTimeout) {
        this.statementTimeout = statementTimeout;
    }

    public int getFetchSize() {
        return fetchSize;
    }

    public void setFetchSize(int fetchSize) {
        this.fetchSize = fetchSize;
    }

    public String getDefaultSchema() {
        return defaultSchema;
    }

    public void setDefaultSchema(String defaultSchema) {
        this.defaultSchema = defaultSchema;
    }

    public int getMaxSqlLength() {
        return maxSqlLength;
    }

    public void setMaxSqlLength(int maxSqlLength) {
        this.maxSqlLength = maxSqlLength;
    }
}
