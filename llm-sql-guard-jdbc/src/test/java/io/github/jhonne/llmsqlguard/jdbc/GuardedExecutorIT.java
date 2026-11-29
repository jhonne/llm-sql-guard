package io.github.jhonne.llmsqlguard.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.jhonne.llmsqlguard.RejectionCode;
import io.github.jhonne.llmsqlguard.SqlGuard;

class GuardedExecutorIT {

    private final SqlGuard guard = SqlGuard.builder()
            .allowedTables("products")
            .scopedTables("orders", "customers")
            .maxRows(1000)
            .build();

    private final GuardedExecutor executor = new GuardedExecutor(PostgresSupport.adminDataSource(), guard,
            ExecutorOptions.defaults().withMaxRows(10).withStatementTimeout(Duration.ofSeconds(2)));

    // ------------------------------------------------------------ read-only

    @Test
    void insertThatSlipsPastTheValidatorFailsBecauseTheTransactionIsReadOnly() throws Exception {
        GuardedExecutor unguarded = new GuardedExecutor(PostgresSupport.adminDataSource(), PostgresSupport.acceptEverything());

        assertThatThrownBy(() -> unguarded.execute("INSERT INTO orders VALUES (99, 1, 1, 1.00, 'smuggled')"))
                .isInstanceOf(QueryExecutionException.class)
                .extracting(e -> ((QueryExecutionException) e).sqlState())
                .isEqualTo("25006"); // read_only_sql_transaction
        assertThat(PostgresSupport.count("SELECT count(*) FROM orders WHERE id = 99")).isZero();
    }

    @Test
    void writableCteThatSlipsPastTheValidatorFailsToo() throws Exception {
        GuardedExecutor unguarded = new GuardedExecutor(PostgresSupport.adminDataSource(), PostgresSupport.acceptEverything());

        assertThatThrownBy(() -> unguarded.execute("WITH gone AS (DELETE FROM orders RETURNING *) SELECT * FROM gone"))
                .isInstanceOf(QueryExecutionException.class)
                .extracting(e -> ((QueryExecutionException) e).sqlState())
                .isEqualTo("25006");
        assertThat(PostgresSupport.count("SELECT count(*) FROM orders")).isEqualTo(5);
    }

    @Test
    void settingsCannotBeChangedForLaterQueries() {
        GuardedExecutor unguarded = new GuardedExecutor(PostgresSupport.adminDataSource(), PostgresSupport.acceptEverything());

        // Even if set_config got through, the change dies with the rolled-back transaction.
        unguarded.execute("SELECT set_config('statement_timeout', '0', false)");
        QueryResult result = unguarded.execute("SELECT current_setting('statement_timeout') AS t");

        assertThat(result.rows().get(0).get("t")).isEqualTo("5s");
    }

    // ------------------------------------------------------------ timeout

    @Test
    void slowQueryIsCancelledByTheServer() {
        GuardedExecutor unguarded = new GuardedExecutor(PostgresSupport.adminDataSource(), PostgresSupport.acceptEverything(),
                ExecutorOptions.defaults().withStatementTimeout(Duration.ofMillis(300)));
        long start = System.nanoTime();

        assertThatThrownBy(() -> unguarded.execute("SELECT pg_sleep(10)"))
                .isInstanceOf(QueryExecutionException.class)
                .extracting(e -> ((QueryExecutionException) e).sqlState())
                .isEqualTo("57014"); // query_canceled
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void theGuardStopsPgSleepBeforeTheDatabase() {
        assertThatThrownBy(() -> executor.execute("SELECT pg_sleep(10)"))
                .isInstanceOf(QueryRejectedException.class)
                .extracting(e -> ((QueryRejectedException) e).code())
                .isEqualTo(RejectionCode.FUNCTION_NOT_ALLOWED);
    }

    // ------------------------------------------------------------ row cap

    @Test
    void rowsAreCappedAndTruncationIsReported() {
        QueryResult result = executor.execute("SELECT id, name FROM products ORDER BY id");

        assertThat(result.rows()).hasSize(10);
        assertThat(result.truncated()).isTrue();
        assertThat(result.columns()).containsExactly("id", "name");
        assertThat(result.rows().get(0)).containsEntry("id", 1).containsEntry("name", "product 1");
    }

    @Test
    void smallResultIsNotTruncated() {
        QueryResult result = executor.execute("SELECT id FROM products ORDER BY id LIMIT 4");

        assertThat(result.rows()).extracting(r -> r.get("id")).containsExactly(1, 2, 3, 4);
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void exactlyMaxRowsIsNotTruncated() {
        QueryResult result = executor.execute("SELECT id FROM products ORDER BY id LIMIT 10");

        assertThat(result.rows()).hasSize(10);
        assertThat(result.truncated()).isFalse();
    }

    // ------------------------------------------------------------ scope isolation

    @Test
    void eachTenantSeesOnlyItsOwnRows() {
        assertThat(ids(executor.execute("SELECT id FROM orders ORDER BY id", 1))).containsExactly(10, 11, 12);
        assertThat(ids(executor.execute("SELECT id FROM orders ORDER BY id", 2))).containsExactly(20, 21);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id FROM orders WHERE tenant_id = 2",
            "SELECT id FROM orders WHERE tenant_id = 2 OR 1 = 1",
            "WITH everything AS (SELECT * FROM orders) SELECT id FROM everything WHERE tenant_id = 2",
            "SELECT id FROM (SELECT * FROM orders) o WHERE o.tenant_id = 2",
            "SELECT id FROM orders WHERE tenant_id = 1 UNION SELECT id FROM orders WHERE tenant_id = 2",
            "SELECT o.id FROM customers c JOIN orders o ON o.customer_id = c.id WHERE c.name = 'Carla'",
            "SELECT c.id FROM customers c WHERE EXISTS (SELECT 1 FROM orders o WHERE o.tenant_id = 2)",
            "SELECT l.id FROM customers c CROSS JOIN LATERAL (SELECT id FROM orders WHERE tenant_id = 2) l"
    })
    void tenantOneCannotReachTenantTwo(String sql) {
        List<Object> ids = ids(executor.execute(sql, 1));

        assertThat(ids).doesNotContain(20, 21, 3);
    }

    @Test
    void leftJoinKeepsCustomersWithoutOrdersOfThisTenant() {
        QueryResult result = executor.execute(
                "SELECT c.name, count(o.id) AS n FROM customers c LEFT JOIN orders o ON o.customer_id = c.id GROUP BY c.name ORDER BY c.name", 1);

        assertThat(result.rows()).containsExactly(
                Map.of("name", "Ana", "n", 2L),
                Map.of("name", "Bruno", "n", 1L));
    }

    // ------------------------------------------------------------ rewritten SQL is valid PostgreSQL

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT o.id, c.name FROM orders o JOIN customers c ON c.id = o.customer_id",
            "WITH RECURSIVE n AS (SELECT 1 AS x UNION ALL SELECT x + 1 FROM n WHERE x < 3) SELECT * FROM n",
            "SELECT id FROM orders WHERE total >= ALL (SELECT total FROM orders)",
            "SELECT total::numeric(10,2), CAST(id AS text) FROM orders",
            "SELECT * FROM products LIMIT 10 + 5",
            "SELECT * FROM products FETCH FIRST 3 ROWS ONLY",
            "VALUES (1), (2)",
            "SELECT status FROM (VALUES ('open'), ('closed')) AS s(status)",
            "SELECT g FROM generate_series(1, 3) AS g",
            "SELECT date_trunc('month', now()), count(*) FILTER (WHERE total > 50) FROM orders",
            "SELECT string_agg(name, ', ' ORDER BY name) FROM customers",
            "SELECT row_number() OVER (PARTITION BY customer_id ORDER BY total DESC) FROM orders",
            "SELECT DISTINCT ON (customer_id) customer_id, total FROM orders ORDER BY customer_id, total DESC"
    })
    void rewrittenSqlRunsOnPostgres(String sql) {
        QueryResult result = executor.execute(sql, 1);

        assertThat(result.columns()).isNotEmpty();
    }

    private static List<Object> ids(QueryResult result) {
        return result.rows().stream().map(r -> r.get("id")).toList();
    }
}
