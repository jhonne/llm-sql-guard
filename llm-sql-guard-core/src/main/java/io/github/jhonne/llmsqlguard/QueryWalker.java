package io.github.jhonne.llmsqlguard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.AnyComparisonExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;

/**
 * Walks a parsed SELECT with lexical scopes, the way PostgreSQL resolves names:
 * <ul>
 *   <li>a table name that matches a CTE visible at that point is a CTE reference; anything else is a
 *       real table and must be on the allowlist (so a CTE cannot hide a forbidden table, and a CTE
 *       defined in an inner query does not shadow a real table in an outer one);</li>
 *   <li>every real reference to a scoped table is remembered together with the query block it belongs
 *       to, so the scope filter can be added to that exact block.</li>
 * </ul>
 * Anything the walker does not recognize is rejected.
 */
final class QueryWalker {

    /** A real table reference that needs the scope filter. */
    record ScopeTarget(PlainSelect block, Table table, Join join, String column) {
    }

    /** One query block (or a CTE namespace). Parent links give outer scopes. */
    private static final class Block {
        final Block parent;
        final Set<String> cteNames = new HashSet<>();
        /** qualifier (alias or table name) -> real table key, or null for derived sources (subquery, CTE, function). */
        final Map<String, String> sources = new HashMap<>();
        final Set<String> outputAliases = new HashSet<>();

        Block(Block parent) {
            this.parent = parent;
        }

        boolean isCte(String name) {
            for (Block b = this; b != null; b = b.parent) {
                if (b.cteNames.contains(name)) {
                    return true;
                }
            }
            return false;
        }
    }

    private final GuardConfig config;
    private final Set<Table> visitedTables = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<String> realTables = new LinkedHashSet<>();
    private final List<ScopeTarget> scopeTargets = new ArrayList<>();

    QueryWalker(GuardConfig config) {
        this.config = config;
    }

    Set<Table> visitedTables() {
        return visitedTables;
    }

    Set<String> realTables() {
        return realTables;
    }

    List<ScopeTarget> scopeTargets() {
        return scopeTargets;
    }

    void walk(Select select) {
        walkSelect(select, new Block(null));
    }

    // ---------------------------------------------------------------- selects

    private void walkSelect(Select select, Block outer) {
        if (select.getForMode() != null || select.getForUpdate() != null || select.getForClause() != null) {
            throw new Rejection(RejectionCode.LOCKING_CLAUSE, "Locking clauses (FOR UPDATE / FOR SHARE) are not allowed");
        }

        Block scope = walkWithItems(select.getWithItemsList(), outer);

        switch (select) {
            case LateralSubSelect lateral -> walkSelect(lateral.getSelect(), scope);
            case ParenthesedSelect parenthesed -> walkSelect(parenthesed.getSelect(), scope);
            case PlainSelect plain -> walkPlainSelect(plain, scope);
            case SetOperationList setOperation -> {
                for (Select branch : setOperation.getSelects()) {
                    walkSelect(branch, scope);
                }
                visitOrderBy(setOperation.getOrderByElements(), scope);
            }
            case Values values -> visit(values.getExpressions(), scope);
            default -> throw new Rejection(RejectionCode.UNSUPPORTED_CONSTRUCT,
                    "Unsupported query form: " + select.getClass().getSimpleName());
        }

        if (select.getLimit() != null) {
            visit(select.getLimit().getRowCount(), scope);
            visit(select.getLimit().getOffset(), scope);
        }
        if (select.getOffset() != null) {
            visit(select.getOffset().getOffset(), scope);
        }
        if (select.getFetch() != null) {
            visit(select.getFetch().getExpression(), scope);
        }
        if (!(select instanceof SetOperationList) && !(select instanceof PlainSelect)) {
            visitOrderBy(select.getOrderByElements(), scope);
        }
    }

    private Block walkWithItems(List<WithItem<?>> items, Block outer) {
        if (items == null || items.isEmpty()) {
            return outer;
        }
        boolean recursive = items.stream().anyMatch(WithItem::isRecursive);
        Block all = new Block(outer);
        for (WithItem<?> item : items) {
            all.cteNames.add(Identifiers.normalize(item.getAliasName()));
        }
        Block visibleSoFar = new Block(outer);
        for (WithItem<?> item : items) {
            if (!(item.getStatement() instanceof ParenthesedSelect body)) {
                throw new Rejection(RejectionCode.WRITABLE_CTE,
                        "CTE '" + item.getAliasName() + "' is not a SELECT (writable CTEs are not allowed)");
            }
            // Non-recursive: a CTE sees only the CTEs before it. Recursive: all of them, including itself.
            walkSelect(body, recursive ? all : visibleSoFar);
            visibleSoFar.cteNames.add(Identifiers.normalize(item.getAliasName()));
        }
        return all;
    }

    private void walkPlainSelect(PlainSelect select, Block parent) {
        if ((select.getIntoTables() != null && !select.getIntoTables().isEmpty())
                || select.getIntoTempTable() != null || select.getMySqlSelectIntoClause() != null) {
            throw new Rejection(RejectionCode.SELECT_INTO, "SELECT ... INTO is not allowed");
        }

        Block block = new Block(parent);
        List<Expression> joinConditions = new ArrayList<>();

        if (select.getFromItem() != null) {
            walkFromItem(select.getFromItem(), select, null, block, joinConditions);
        }
        if (select.getJoins() != null) {
            for (Join join : select.getJoins()) {
                walkFromItem(join.getFromItem(), select, join, block, joinConditions);
                if (join.getOnExpressions() != null) {
                    joinConditions.addAll(join.getOnExpressions());
                }
                if (join.getUsingColumns() != null) {
                    join.getUsingColumns().forEach(c -> visit(c, block));
                }
            }
        }

        if (select.getSelectItems() != null) {
            for (SelectItem<?> item : select.getSelectItems()) {
                if (item.getAlias() != null) {
                    block.outputAliases.add(Identifiers.normalize(item.getAlias().getName()));
                }
            }
            for (SelectItem<?> item : select.getSelectItems()) {
                visit(item.getExpression(), block);
            }
        }
        if (select.getDistinct() != null && select.getDistinct().getOnSelectItems() != null) {
            select.getDistinct().getOnSelectItems().forEach(i -> visit(i.getExpression(), block));
        }
        joinConditions.forEach(e -> visit(e, block));
        visit(select.getWhere(), block);
        GroupByElement groupBy = select.getGroupBy();
        if (groupBy != null) {
            visit(groupBy.getGroupByExpressionList(), block);
            if (groupBy.getGroupingSets() != null) {
                groupBy.getGroupingSets().forEach(set -> visit(set, block));
            }
        }
        visit(select.getHaving(), block);
        visit(select.getQualify(), block);
        visitOrderBy(select.getOrderByElements(), block);
        if (select.getWindowDefinitions() != null) {
            select.getWindowDefinitions().forEach(w -> {
                if (w.getAllExpressions() != null) {
                    w.getAllExpressions().forEach(e -> visit(e, block));
                }
            });
        }
    }

    private void walkFromItem(FromItem item, PlainSelect owner, Join join, Block block, List<Expression> joinConditions) {
        switch (item) {
            case Table table -> walkTable(table, owner, join, block);
            case LateralSubSelect lateral -> {
                walkSelect(lateral.getSelect(), block);
                registerDerived(lateral.getAlias(), block);
            }
            case ParenthesedSelect subquery -> {
                walkSelect(subquery.getSelect(), block);
                registerDerived(subquery.getAlias(), block);
            }
            case TableFunction function -> {
                visit(function.getFunction(), block);
                if (function.getFunctions() != null) {
                    function.getFunctions().forEach(f -> visit(f, block));
                }
                registerDerived(function.getAlias(), block);
            }
            case ParenthesedFromItem parenthesed -> {
                // Tables inside "(a JOIN b ON ...)" get their scope filter in the enclosing WHERE.
                walkFromItem(parenthesed.getFromItem(), owner, null, block, joinConditions);
                if (parenthesed.getJoins() != null) {
                    for (Join inner : parenthesed.getJoins()) {
                        walkFromItem(inner.getFromItem(), owner, null, block, joinConditions);
                        if (inner.getOnExpressions() != null) {
                            joinConditions.addAll(inner.getOnExpressions());
                        }
                    }
                }
                registerDerived(parenthesed.getAlias(), block);
            }
            case Values values -> {
                visit(values.getExpressions(), block);
                registerDerived(values.getAlias(), block);
            }
            default -> throw new Rejection(RejectionCode.UNSUPPORTED_CONSTRUCT,
                    "Unsupported FROM item: " + item.getClass().getSimpleName());
        }
    }

    private void walkTable(Table table, PlainSelect owner, Join join, Block block) {
        visitedTables.add(table);
        if (table.getDatabase() != null && table.getDatabaseName() != null) {
            throw new Rejection(RejectionCode.TABLE_NOT_ALLOWED,
                    "Three-part table names are not allowed: " + table.getFullyQualifiedName());
        }
        String name = Identifiers.normalize(table.getName());
        String qualifier = table.getAlias() != null ? Identifiers.normalize(table.getAlias().getName()) : name;

        if (table.getSchemaName() == null && block.isCte(name)) {
            block.sources.put(qualifier, null);
            return;
        }

        String schema = table.getSchemaName() == null ? config.defaultSchema() : Identifiers.normalize(table.getSchemaName());
        String key = schema + "." + name;
        if (!config.allowedTables().contains(key)) {
            throw new Rejection(RejectionCode.TABLE_NOT_ALLOWED, "Table not allowed: " + key);
        }
        realTables.add(key);
        block.sources.put(qualifier, key);

        String scopeColumn = config.scopedTables().get(key);
        if (scopeColumn != null) {
            scopeTargets.add(new ScopeTarget(owner, table, join, scopeColumn));
        }
    }

    private static void registerDerived(net.sf.jsqlparser.expression.Alias alias, Block block) {
        if (alias != null) {
            block.sources.put(Identifiers.normalize(alias.getName()), null);
        }
    }

    // ---------------------------------------------------------------- expressions

    private void visitOrderBy(List<OrderByElement> elements, Block block) {
        if (elements != null) {
            elements.forEach(e -> visit(e.getExpression(), block));
        }
    }

    private void visit(Expression expression, Block block) {
        if (expression != null) {
            expression.accept(new ExpressionChecker(block), null);
        }
    }

    /** Visits every sub-expression; checks functions, parameters and columns; descends into subqueries. */
    private final class ExpressionChecker extends ExpressionVisitorAdapter<Void> {

        private final Block block;

        ExpressionChecker(Block block) {
            this.block = block;
        }

        @Override
        public <S> Void visit(Function function, S context) {
            checkFunction(function.getMultipartName());
            if (isCountStar(function)) {
                // count(*) reads no column values; its star is not SELECT *.
                return null;
            }
            return super.visit(function, context);
        }

        @Override
        public <S> Void visit(AnalyticExpression expression, S context) {
            checkFunction(List.of(expression.getName()));
            return super.visit(expression, context);
        }

        @Override
        public <S> Void visit(JdbcParameter parameter, S context) {
            throw new Rejection(RejectionCode.PARAMETER_NOT_ALLOWED, "Bind parameters are not allowed in the input");
        }

        @Override
        public <S> Void visit(JdbcNamedParameter parameter, S context) {
            throw new Rejection(RejectionCode.PARAMETER_NOT_ALLOWED, "Bind parameters are not allowed in the input");
        }

        @Override
        public <S> Void visit(Select select, S context) {
            walkSelect(select, block);
            return null;
        }

        @Override
        public <S> Void visit(ParenthesedSelect select, S context) {
            walkSelect(select, block);
            return null;
        }

        @Override
        public <S> Void visit(AnyComparisonExpression expression, S context) {
            // "x > ALL (SELECT ...)": the adapter does not descend here on its own.
            if (expression.getSelect() != null) {
                walkSelect(expression.getSelect(), block);
            }
            return null;
        }

        @Override
        public <S> Void visit(Column column, S context) {
            checkColumn(column, block);
            return null;
        }

        @Override
        public <S> Void visit(AllTableColumns columns, S context) {
            String qualifier = Identifiers.normalize(columns.getTable().getName());
            String table = resolve(qualifier, block);
            if (table != null && config.allowedColumns().containsKey(table)) {
                throw new Rejection(RejectionCode.COLUMN_NOT_ALLOWED,
                        qualifier + ".* is not allowed: table " + table + " has a column allowlist");
            }
            return null;
        }

        @Override
        public <S> Void visit(AllColumns columns, S context) {
            for (String table : block.sources.values()) {
                if (table != null && config.allowedColumns().containsKey(table)) {
                    throw new Rejection(RejectionCode.COLUMN_NOT_ALLOWED,
                            "SELECT * is not allowed: table " + table + " has a column allowlist");
                }
            }
            return null;
        }
    }

    private static boolean isCountStar(Function function) {
        return function.isAllColumns()
                || (function.getParameters() != null && function.getParameters().size() == 1
                && function.getParameters().get(0).getClass() == AllColumns.class);
    }

    private void checkFunction(List<String> multipartName) {
        if (multipartName == null || multipartName.isEmpty()) {
            return;
        }
        String name = multipartName.get(multipartName.size() - 1);
        if (config.blockedFunctions().isBlocked(name)) {
            throw new Rejection(RejectionCode.FUNCTION_NOT_ALLOWED, "Function not allowed: " + Identifiers.normalize(name));
        }
    }

    // ---------------------------------------------------------------- columns

    private void checkColumn(Column column, Block block) {
        if (config.allowedColumns().isEmpty()) {
            return;
        }
        String name = Identifiers.normalize(column.getColumnName());
        Table qualifierTable = column.getTable();
        if (qualifierTable == null || qualifierTable.getName() == null) {
            checkUnqualifiedColumn(name, block);
            return;
        }
        String qualifier = Identifiers.normalize(qualifierTable.getName());
        String table = resolve(qualifier, block);
        if (table != null && !columnAllowed(table, name)) {
            throw new Rejection(RejectionCode.COLUMN_NOT_ALLOWED, "Column not allowed: " + table + "." + name);
        }
    }

    /**
     * An unqualified column could come from any table in scope, so it must be allowed by every
     * column-restricted table visible here. A name equal to a restricted table's alias is a whole-row
     * reference ({@code SELECT u FROM users u}) and is rejected.
     */
    private void checkUnqualifiedColumn(String name, Block block) {
        if (block.outputAliases.contains(name)) {
            return;
        }
        for (Block b = block; b != null; b = b.parent) {
            for (Map.Entry<String, String> source : b.sources.entrySet()) {
                String table = source.getValue();
                if (table == null || !config.allowedColumns().containsKey(table)) {
                    continue;
                }
                if (source.getKey().equals(name)) {
                    throw new Rejection(RejectionCode.COLUMN_NOT_ALLOWED,
                            "Whole-row reference to " + table + " is not allowed: it has a column allowlist");
                }
                if (!columnAllowed(table, name)) {
                    throw new Rejection(RejectionCode.COLUMN_NOT_ALLOWED,
                            "Column not allowed: " + name + " (qualify it if it belongs to another table)");
                }
            }
        }
    }

    private boolean columnAllowed(String table, String column) {
        Set<String> allowed = config.allowedColumns().get(table);
        return allowed == null || allowed.contains(column);
    }

    /** Resolves a qualifier through the enclosing blocks. Returns the real table key, or null. */
    private static String resolve(String qualifier, Block block) {
        for (Block b = block; b != null; b = b.parent) {
            if (b.sources.containsKey(qualifier)) {
                return b.sources.get(qualifier);
            }
        }
        return null;
    }
}
