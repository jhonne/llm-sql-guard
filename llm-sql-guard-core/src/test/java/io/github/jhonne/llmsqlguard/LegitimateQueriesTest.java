package io.github.jhonne.llmsqlguard;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Queries that must pass, with the exact SQL the guard hands back. These pin down where the scope
 * filter lands (every query block that reads a scoped table, including CTEs, subqueries, UNION branches
 * and LATERAL) and how LIMIT is enforced.
 */
class LegitimateQueriesTest {

    private final SqlGuard guard = TestGuards.standard();

    static Stream<Arguments> queries() {
        return Stream.of(
                ok("simple scoped read",
                        "SELECT id, total FROM orders",
                        "SELECT id, total FROM orders WHERE orders.tenant_id = ? LIMIT 100", 1),
                ok("existing WHERE with OR is parenthesized before AND",
                        "SELECT o.id FROM orders o WHERE o.total > 10 OR o.status = 'open'",
                        "SELECT o.id FROM orders o WHERE (o.total > 10 OR o.status = 'open') AND o.tenant_id = ? LIMIT 100", 1),
                ok("attempt to widen the tenant with OR 1 = 1 is neutralized",
                        "SELECT * FROM orders WHERE tenant_id = 2 OR 1 = 1",
                        "SELECT * FROM orders WHERE (tenant_id = 2 OR 1 = 1) AND orders.tenant_id = ? LIMIT 100", 1),
                ok("shared table, small LIMIT kept",
                        "SELECT * FROM products LIMIT 5",
                        "SELECT * FROM products LIMIT 5", 0),
                ok("LIMIT above the cap is lowered",
                        "SELECT * FROM products LIMIT 5000",
                        "SELECT * FROM products LIMIT 100", 0),
                ok("computed LIMIT is capped with LEAST",
                        "SELECT * FROM products LIMIT 10 + 5",
                        "SELECT * FROM products LIMIT LEAST(10 + 5, 100)", 0),
                ok("LIMIT ALL is replaced",
                        "SELECT * FROM products LIMIT ALL",
                        "SELECT * FROM products LIMIT 100", 0),
                ok("FETCH FIRST under the cap is kept",
                        "SELECT * FROM products FETCH FIRST 10 ROWS ONLY",
                        "SELECT * FROM products FETCH FIRST 10 ROWS ONLY", 0),
                ok("FETCH FIRST over the cap becomes LIMIT",
                        "SELECT * FROM products FETCH FIRST 1000 ROWS ONLY",
                        "SELECT * FROM products LIMIT 100", 0),
                ok("OFFSET is kept",
                        "SELECT id FROM products ORDER BY id OFFSET 20",
                        "SELECT id FROM products ORDER BY id LIMIT 100 OFFSET 20", 0),
                ok("inner join: both sides filtered",
                        "SELECT o.id, c.name FROM orders o JOIN customers c ON c.id = o.customer_id",
                        "SELECT o.id, c.name FROM orders o JOIN customers c ON c.id = o.customer_id WHERE o.tenant_id = ? AND c.tenant_id = ? LIMIT 100", 2),
                ok("left join: right side filtered in ON so unmatched rows survive",
                        "SELECT c.name, o.id FROM customers c LEFT JOIN orders o ON o.customer_id = c.id",
                        "SELECT c.name, o.id FROM customers c LEFT JOIN orders o ON (o.customer_id = c.id) AND o.tenant_id = ? WHERE c.tenant_id = ? LIMIT 100", 2),
                ok("join with USING",
                        "SELECT * FROM orders o JOIN customers c USING (id)",
                        "SELECT * FROM orders o JOIN customers c USING (id) WHERE o.tenant_id = ? AND c.tenant_id = ? LIMIT 100", 2),
                ok("parenthesized join",
                        "SELECT * FROM (orders o JOIN customers c ON c.id = o.customer_id)",
                        "SELECT * FROM (orders o JOIN customers c ON c.id = o.customer_id) WHERE o.tenant_id = ? AND c.tenant_id = ? LIMIT 100", 2),
                ok("CTE: filter goes inside the CTE body",
                        "WITH big AS (SELECT * FROM orders WHERE total > 100) SELECT * FROM big",
                        "WITH big AS (SELECT * FROM orders WHERE (total > 100) AND orders.tenant_id = ?) SELECT * FROM big LIMIT 100", 1),
                ok("CTE that tries to escape the scope is still filtered",
                        "WITH all_orders AS (SELECT * FROM orders) SELECT * FROM all_orders WHERE tenant_id <> 7",
                        "WITH all_orders AS (SELECT * FROM orders WHERE orders.tenant_id = ?) SELECT * FROM all_orders WHERE tenant_id <> 7 LIMIT 100", 1),
                ok("CTE named like the scoped table: the real table inside is filtered",
                        "WITH orders AS (SELECT * FROM orders WHERE total > 0) SELECT * FROM orders",
                        "WITH orders AS (SELECT * FROM orders WHERE (total > 0) AND orders.tenant_id = ?) SELECT * FROM orders LIMIT 100", 1),
                ok("recursive CTE over a shared table",
                        "WITH RECURSIVE tree AS (SELECT id, parent_id FROM categories WHERE parent_id IS NULL UNION ALL SELECT c.id, c.parent_id FROM categories c JOIN tree t ON c.parent_id = t.id) SELECT * FROM tree",
                        "WITH RECURSIVE tree AS (SELECT id, parent_id FROM categories WHERE parent_id IS NULL UNION ALL SELECT c.id, c.parent_id FROM categories c JOIN tree t ON c.parent_id = t.id) SELECT * FROM tree LIMIT 100", 0),
                ok("UNION: every branch filtered, LIMIT on the whole",
                        "SELECT id FROM orders UNION ALL SELECT id FROM customers",
                        "SELECT id FROM orders WHERE orders.tenant_id = ? UNION ALL SELECT id FROM customers WHERE customers.tenant_id = ? LIMIT 100", 2),
                ok("EXISTS subquery filtered",
                        "SELECT * FROM customers c WHERE EXISTS (SELECT 1 FROM orders o WHERE o.customer_id = c.id)",
                        "SELECT * FROM customers c WHERE (EXISTS (SELECT 1 FROM orders o WHERE (o.customer_id = c.id) AND o.tenant_id = ?)) AND c.tenant_id = ? LIMIT 100", 2),
                ok("subquery under ALL filtered",
                        "SELECT id FROM orders WHERE total >= ALL (SELECT total FROM orders)",
                        "SELECT id FROM orders WHERE (total >= ALL(SELECT total FROM orders WHERE orders.tenant_id = ?)) AND orders.tenant_id = ? LIMIT 100", 2),
                ok("nested subqueries: every level filtered",
                        "SELECT * FROM orders o WHERE o.id IN (SELECT id FROM orders o2 WHERE o2.total > (SELECT avg(total) FROM orders))",
                        "SELECT * FROM orders o WHERE (o.id IN (SELECT id FROM orders o2 WHERE (o2.total > (SELECT avg(total) FROM orders WHERE orders.tenant_id = ?)) AND o2.tenant_id = ?)) AND o.tenant_id = ? LIMIT 100", 3),
                ok("subquery in FROM filtered",
                        "SELECT x.total FROM (SELECT total FROM orders) x",
                        "SELECT x.total FROM (SELECT total FROM orders WHERE orders.tenant_id = ?) x LIMIT 100", 1),
                ok("scalar subquery in the select list filtered",
                        "SELECT c.name, (SELECT count(*) FROM orders o WHERE o.customer_id = c.id) AS n FROM customers c",
                        "SELECT c.name, (SELECT count(*) FROM orders o WHERE (o.customer_id = c.id) AND o.tenant_id = ?) AS n FROM customers c WHERE c.tenant_id = ? LIMIT 100", 2),
                ok("LATERAL subquery filtered",
                        "SELECT c.name, l.total FROM customers c CROSS JOIN LATERAL (SELECT o.total FROM orders o WHERE o.customer_id = c.id ORDER BY o.total DESC LIMIT 1) l",
                        "SELECT c.name, l.total FROM customers c CROSS JOIN LATERAL(SELECT o.total FROM orders o WHERE (o.customer_id = c.id) AND o.tenant_id = ? ORDER BY o.total DESC LIMIT 1) l WHERE c.tenant_id = ? LIMIT 100", 2),
                ok("schema-qualified scoped table",
                        "SELECT * FROM public.orders",
                        "SELECT * FROM public.orders WHERE public.orders.tenant_id = ? LIMIT 100", 1),
                ok("unquoted names are case-insensitive",
                        "SELECT ID FROM ORDERS",
                        "SELECT ID FROM ORDERS WHERE ORDERS.tenant_id = ? LIMIT 100", 1),
                ok("quoted lower-case name is the same table",
                        "SELECT * FROM \"orders\"",
                        "SELECT * FROM \"orders\" WHERE \"orders\".tenant_id = ? LIMIT 100", 1),
                ok("aggregate with GROUP BY and ORDER BY",
                        "SELECT status, count(*) FROM orders GROUP BY status ORDER BY 2 DESC",
                        "SELECT status, count(*) FROM orders WHERE orders.tenant_id = ? GROUP BY status ORDER BY 2 DESC LIMIT 100", 1),
                ok("window function",
                        "SELECT row_number() OVER (PARTITION BY status ORDER BY total) FROM orders",
                        "SELECT row_number() OVER (PARTITION BY status ORDER BY total) FROM orders WHERE orders.tenant_id = ? LIMIT 100", 1),
                ok("SQL-looking text inside a string literal is just data",
                        "SELECT * FROM orders WHERE note = 'a''; DROP TABLE orders --'",
                        "SELECT * FROM orders WHERE (note = 'a''; DROP TABLE orders --') AND orders.tenant_id = ? LIMIT 100", 1),
                ok("comments are dropped from the output",
                        "SELECT id /* the id */ FROM products -- trailing comment",
                        "SELECT id FROM products LIMIT 100", 0),
                ok("trailing semicolon is fine",
                        "SELECT id FROM products;",
                        "SELECT id FROM products LIMIT 100", 0),
                ok("harmless table function",
                        "SELECT g FROM generate_series(1, 3) AS g",
                        "SELECT g FROM generate_series(1, 3) AS g LIMIT 100", 0),
                ok("date arithmetic and casts",
                        "SELECT o.id, CAST(o.total AS text) FROM orders o WHERE o.created_at > now() - interval '7 days'",
                        "SELECT o.id, CAST(o.total AS text) FROM orders o WHERE (o.created_at > now() - INTERVAL '7 days') AND o.tenant_id = ? LIMIT 100", 1));
    }

    private static Arguments ok(String name, String sql, String expected, int parameters) {
        return Arguments.of(name, sql, expected, parameters);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("queries")
    void acceptsAndRewrites(String name, String sql, String expectedSql, int expectedParameters) {
        GuardResult result = guard.check(sql, TestGuards.TENANT);

        assertThat(result).isInstanceOf(GuardResult.Accepted.class);
        GuardResult.Accepted accepted = (GuardResult.Accepted) result;
        assertThat(accepted.sql()).isEqualTo(expectedSql);
        assertThat(accepted.parameters()).hasSize(expectedParameters).allMatch(TestGuards.TENANT::equals);
        assertThat(accepted.sql().chars().filter(c -> c == '?').count())
                .as("one placeholder per parameter (no literal contains '?')")
                .isEqualTo(expectedParameters);
    }
}
