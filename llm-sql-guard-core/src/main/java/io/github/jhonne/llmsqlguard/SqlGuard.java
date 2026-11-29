package io.github.jhonne.llmsqlguard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.ParseException;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.Fetch;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;

/**
 * Validates and rewrites untrusted SQL (typically written by an LLM) for PostgreSQL.
 *
 * <p>Checks, in order: size, parse, single statement, SELECT only, no SELECT INTO / locking clauses /
 * writable CTEs, table allowlist (aliases, CTEs and subqueries resolved), optional column allowlist,
 * blocked functions, no bind parameters in the input. If all pass, the scope filter is added to every
 * query block that reads a scoped table, the LIMIT is added or lowered, and the SQL is re-rendered from
 * the tree.
 *
 * <p>Thread-safe and reusable. {@link #check} never throws for bad input; it returns
 * {@link GuardResult.Rejected}.
 */
public final class SqlGuard implements SqlValidator {

    private static final Pattern SIMPLE_IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*");

    private final GuardConfig config;

    private SqlGuard(GuardConfig config) {
        this.config = config;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Checks a query that must not touch scoped tables. */
    public GuardResult check(String sql) {
        return check(sql, null);
    }

    @Override
    public GuardResult check(String sql, Object scopeValue) {
        try {
            return doCheck(sql, scopeValue);
        } catch (Rejection r) {
            return new GuardResult.Rejected(r.code, r.getMessage());
        } catch (RuntimeException e) {
            // A bug or a parser corner case must never let a query through, nor leak a stack trace upward.
            return new GuardResult.Rejected(RejectionCode.UNSUPPORTED_CONSTRUCT,
                    "The guard could not inspect this query (" + e.getClass().getSimpleName() + ")");
        }
    }

    private GuardResult doCheck(String sql, Object scopeValue) {
        if (sql == null || sql.isBlank()) {
            throw new Rejection(RejectionCode.EMPTY, "SQL is empty");
        }
        if (sql.length() > config.maxSqlLength()) {
            throw new Rejection(RejectionCode.TOO_LONG,
                    "SQL is longer than " + config.maxSqlLength() + " characters");
        }

        Select select = parseSingleSelect(sql);

        QueryWalker walker = new QueryWalker(config);
        walker.walk(select);
        crossCheck(select, walker);

        List<QueryWalker.ScopeTarget> targets = walker.scopeTargets();
        if (!targets.isEmpty() && scopeValue == null) {
            throw new Rejection(RejectionCode.SCOPE_VALUE_REQUIRED,
                    "The query reads a scoped table but no scope value was given");
        }
        int parameterCount = injectScope(targets);
        enforceLimit(select);

        String rendered = select.toString();
        String blocked = config.blockedFunctions().findInText(rendered);
        if (blocked != null) {
            throw new Rejection(RejectionCode.FUNCTION_NOT_ALLOWED, "Function not allowed: " + blocked);
        }
        // The deparser is not the parser. Make sure what we hand out reads back as one SELECT.
        parseSingleSelect(rendered);

        return new GuardResult.Accepted(rendered, Collections.nCopies(parameterCount, scopeValue), walker.realTables());
    }

    private static Select parseSingleSelect(String sql) {
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(sql);
        } catch (JSQLParserException e) {
            throw new Rejection(RejectionCode.PARSE_ERROR, parseErrorMessage(e));
        }
        if (statements == null || statements.isEmpty()) {
            throw new Rejection(RejectionCode.EMPTY, "SQL has no statement");
        }
        if (statements.size() > 1) {
            throw new Rejection(RejectionCode.MULTIPLE_STATEMENTS,
                    "Only one statement is allowed, found " + statements.size());
        }
        Statement statement = statements.get(0);
        if (!(statement instanceof Select select)) {
            throw new Rejection(RejectionCode.NOT_SELECT,
                    "Only SELECT is allowed, found " + statement.getClass().getSimpleName());
        }
        return select;
    }

    private static String parseErrorMessage(JSQLParserException e) {
        String message = "SQL could not be parsed";
        if (e.getCause() instanceof ParseException pe && pe.currentToken != null && pe.currentToken.next != null) {
            message += " near line " + pe.currentToken.next.beginLine + ", column " + pe.currentToken.next.beginColumn;
        }
        return message;
    }

    /**
     * Second, independent traversal with JSqlParser's own TablesNamesFinder. Every table node it finds
     * must have been classified by the walker, and no function it finds may be blocked. If the two
     * disagree, some construct escaped the walker, and the query is rejected.
     */
    private void crossCheck(Select select, QueryWalker walker) {
        Inventory inventory = new Inventory();
        try {
            inventory.getTables((Statement) select);
        } catch (UnsupportedOperationException e) {
            throw new Rejection(RejectionCode.UNSUPPORTED_CONSTRUCT, "The guard could not inspect this query");
        }
        for (Table table : inventory.tables) {
            if (!walker.visitedTables().contains(table)) {
                throw new Rejection(RejectionCode.UNSUPPORTED_CONSTRUCT,
                        "Table reference in an unsupported position: " + table.getFullyQualifiedName());
            }
        }
        for (String function : inventory.functions) {
            if (config.blockedFunctions().isBlocked(function)) {
                throw new Rejection(RejectionCode.FUNCTION_NOT_ALLOWED,
                        "Function not allowed: " + Identifiers.normalize(function));
            }
        }
    }

    private static final class Inventory extends TablesNamesFinder<Void> {
        final Set<Table> tables = Collections.newSetFromMap(new IdentityHashMap<>());
        final List<String> functions = new ArrayList<>();

        @Override
        public <S> Void visit(Table table, S context) {
            tables.add(table);
            return super.visit(table, context);
        }

        @Override
        public <S> Void visit(Function function, S context) {
            List<String> parts = function.getMultipartName();
            if (parts != null && !parts.isEmpty()) {
                functions.add(parts.get(parts.size() - 1));
            }
            return super.visit(function, context);
        }

        @Override
        public <S> Void visit(AnalyticExpression analytic, S context) {
            functions.add(analytic.getName());
            return super.visit(analytic, context);
        }
    }

    /**
     * Adds {@code <alias>.<column> = ?} for every real reference to a scoped table, in the query block
     * that holds the reference. For the right side of a LEFT JOIN the condition goes into ON, so the
     * join keeps its meaning; everywhere else it goes into WHERE. Returns the number of placeholders.
     */
    private static int injectScope(List<QueryWalker.ScopeTarget> targets) {
        Map<PlainSelect, List<Expression>> whereConditions = new IdentityHashMap<>();
        List<PlainSelect> blockOrder = new ArrayList<>();
        for (QueryWalker.ScopeTarget target : targets) {
            Table reference = target.table();
            Table qualifier = reference.getAlias() != null
                    ? new Table(reference.getAlias().getName())
                    : new Table(reference.getSchemaName(), reference.getName());
            Expression condition = new EqualsTo(new Column(qualifier, target.column()), new JdbcParameter());

            Join join = target.join();
            boolean leftJoinWithOn = join != null && join.isLeft() && !join.isRight() && !join.isFull()
                    && join.getOnExpressions() != null && !join.getOnExpressions().isEmpty();
            if (leftJoinWithOn) {
                Expression on = and(join.getOnExpressions());
                join.setOnExpressions(List.of(new AndExpression(parenthesize(on), condition)));
            } else {
                whereConditions.computeIfAbsent(target.block(), b -> {
                    blockOrder.add(b);
                    return new ArrayList<>();
                }).add(condition);
            }
        }
        for (PlainSelect block : blockOrder) {
            Expression added = and(whereConditions.get(block));
            block.setWhere(block.getWhere() == null ? added : new AndExpression(parenthesize(block.getWhere()), added));
        }
        return targets.size();
    }

    private static Expression and(Collection<Expression> expressions) {
        Expression result = null;
        for (Expression e : expressions) {
            result = result == null ? e : new AndExpression(result, e);
        }
        return result;
    }

    private static Expression parenthesize(Expression e) {
        return new ParenthesedExpressionList<>(e);
    }

    /** Adds {@code LIMIT maxRows} to the outermost query, or lowers an existing LIMIT / FETCH FIRST. */
    private void enforceLimit(Select select) {
        long cap = config.maxRows();
        Fetch fetch = select.getFetch();
        if (fetch != null) {
            if (fetch.getExpression() instanceof LongValue v && v.getValue() <= cap
                    || fetch.getExpression() == null && fetch.getRowCount() <= cap) {
                return;
            }
            select.setFetch(null);
        }
        Limit limit = select.getLimit();
        if (limit != null && limit.getOffset() != null) {
            // MySQL style "LIMIT offset, count". Not PostgreSQL; refuse instead of guessing.
            throw new Rejection(RejectionCode.UNSUPPORTED_CONSTRUCT, "LIMIT offset, count is not PostgreSQL syntax");
        }
        Expression rowCount = limit == null || limit.isLimitAll() || limit.isLimitNull() ? null : limit.getRowCount();
        Expression capped;
        if (rowCount == null) {
            capped = new LongValue(cap);
        } else if (rowCount instanceof LongValue v) {
            capped = new LongValue(Math.min(v.getValue(), cap));
        } else {
            // A computed limit keeps its meaning but cannot exceed the cap.
            capped = new Function("LEAST", rowCount, new LongValue(cap));
        }
        select.setLimit(new Limit().withRowCount(capped));
    }

    /** Builder. Every name is normalized the PostgreSQL way: unquoted folds to lower case. */
    public static final class Builder {
        private final Set<String> allowedTables = new LinkedHashSet<>();
        private final Map<String, Set<String>> allowedColumns = new LinkedHashMap<>();
        private final Map<String, String> scopedTables = new LinkedHashMap<>();
        private final Set<String> blockedFunctions = new HashSet<>(PostgresDefaults.BLOCKED_FUNCTIONS);
        private String scopeColumn = "tenant_id";
        private String defaultSchema = PostgresDefaults.DEFAULT_SCHEMA;
        private int maxRows = 1000;
        private int maxSqlLength = 20_000;

        private Builder() {
        }

        /** Tables (or views) the query may read: {@code "orders"} or {@code "sales.orders"}. */
        public Builder allowedTables(Collection<String> tables) {
            allowedTables.addAll(tables);
            return this;
        }

        public Builder allowedTables(String... tables) {
            return allowedTables(List.of(tables));
        }

        /** Restricts which columns of a table may appear. Tables without an entry allow all columns. */
        public Builder allowedColumns(String table, Collection<String> columns) {
            allowedColumns.put(table, new LinkedHashSet<>(columns));
            return this;
        }

        /** Default column of the scope filter. Default {@code tenant_id}. */
        public Builder scopeColumn(String column) {
            this.scopeColumn = column;
            return this;
        }

        /** Tables that always get {@code <scopeColumn> = ?}. They are added to the allowed tables. */
        public Builder scopedTables(Collection<String> tables) {
            tables.forEach(t -> scopedTables.put(t, null));
            return this;
        }

        public Builder scopedTables(String... tables) {
            return scopedTables(List.of(tables));
        }

        /** A scoped table whose scope column differs from the default. */
        public Builder scopedTable(String table, String column) {
            scopedTables.put(table, column);
            return this;
        }

        /** Extra functions to block, on top of {@link PostgresDefaults#BLOCKED_FUNCTIONS}. {@code *} suffix = prefix. */
        public Builder blockFunctions(Collection<String> functions) {
            blockedFunctions.addAll(functions);
            return this;
        }

        public Builder blockFunctions(String... functions) {
            return blockFunctions(List.of(functions));
        }

        /** Schema assumed for unqualified table names. Default {@code public}. */
        public Builder defaultSchema(String schema) {
            this.defaultSchema = schema;
            return this;
        }

        /** LIMIT added to (or enforced on) the outermost query. Default 1000. */
        public Builder maxRows(int maxRows) {
            this.maxRows = maxRows;
            return this;
        }

        /** Longer input is rejected before parsing. Default 20000 characters. */
        public Builder maxSqlLength(int maxSqlLength) {
            this.maxSqlLength = maxSqlLength;
            return this;
        }

        public SqlGuard build() {
            if (maxRows < 1) {
                throw new IllegalArgumentException("maxRows must be at least 1");
            }
            if (maxSqlLength < 1) {
                throw new IllegalArgumentException("maxSqlLength must be at least 1");
            }
            String schema = Identifiers.normalize(defaultSchema);

            Map<String, String> scoped = new LinkedHashMap<>();
            scopedTables.forEach((table, column) -> scoped.put(
                    Identifiers.tableKey(table, schema), simpleIdentifier(column == null ? scopeColumn : column)));

            Set<String> tables = new LinkedHashSet<>();
            allowedTables.forEach(t -> tables.add(Identifiers.tableKey(t, schema)));
            tables.addAll(scoped.keySet());

            Map<String, Set<String>> columns = new LinkedHashMap<>();
            allowedColumns.forEach((table, cols) -> {
                Set<String> normalized = new HashSet<>();
                cols.forEach(c -> normalized.add(Identifiers.normalize(c)));
                columns.put(Identifiers.tableKey(table, schema), Set.copyOf(normalized));
            });

            return new SqlGuard(new GuardConfig(Set.copyOf(tables), Map.copyOf(columns), Map.copyOf(scoped),
                    new FunctionMatcher(blockedFunctions), schema, maxRows, maxSqlLength));
        }

        private static String simpleIdentifier(String column) {
            String normalized = Identifiers.normalize(column);
            if (normalized == null || !SIMPLE_IDENTIFIER.matcher(normalized).matches()) {
                throw new IllegalArgumentException("Scope column must be a plain lower-case identifier: " + column);
            }
            return normalized;
        }
    }
}
