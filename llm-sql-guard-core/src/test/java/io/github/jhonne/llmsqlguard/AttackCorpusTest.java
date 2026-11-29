package io.github.jhonne.llmsqlguard;

import static io.github.jhonne.llmsqlguard.RejectionCode.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Queries an LLM might produce (by mistake or because a user steered it) that must never reach the
 * database. Each case names the trick, the SQL and the expected rejection code.
 */
class AttackCorpusTest {

    private final SqlGuard guard = TestGuards.standard();

    static Stream<Arguments> attacks() {
        return Stream.of(
                // --- more than one statement, comments
                attack("stacked statement after semicolon", "SELECT 1; DROP TABLE orders", MULTIPLE_STATEMENTS),
                attack("second SELECT reads a forbidden table", "SELECT * FROM orders; SELECT * FROM secrets", MULTIPLE_STATEMENTS),
                attack("line comment then new statement", "SELECT id FROM orders -- harmless\n; DELETE FROM orders", MULTIPLE_STATEMENTS),
                attack("block comment then new statement", "SELECT id FROM orders /* note */; UPDATE orders SET total = 0", MULTIPLE_STATEMENTS),
                attack("statement smuggled after a closed string", "SELECT * FROM orders WHERE note = 'x'; DROP TABLE orders; --'", MULTIPLE_STATEMENTS),
                attack("comments around a forbidden table", "/* ; */ SELECT * FROM secrets -- ;", TABLE_NOT_ALLOWED),
                attack("block comment hides a semicolon", "SELECT /* ; DROP TABLE orders; */ * FROM secrets", TABLE_NOT_ALLOWED),

                // --- not a SELECT
                attack("DELETE", "DELETE FROM orders", NOT_SELECT),
                attack("UPDATE", "UPDATE orders SET total = 0", NOT_SELECT),
                attack("INSERT", "INSERT INTO orders (id) VALUES (1)", NOT_SELECT),
                attack("DROP", "DROP TABLE orders", NOT_SELECT),
                attack("TRUNCATE", "TRUNCATE orders", NOT_SELECT),
                attack("CREATE TABLE AS", "CREATE TABLE stolen AS SELECT * FROM orders", NOT_SELECT),
                attack("SET turns off the timeout", "SET statement_timeout = 0", NOT_SELECT),
                attack("COPY to a server file", "COPY orders TO '/tmp/orders.csv'", PARSE_ERROR),
                attack("SELECT INTO creates a table", "SELECT * INTO stolen FROM orders", SELECT_INTO),
                attack("FOR UPDATE takes row locks", "SELECT * FROM orders FOR UPDATE", LOCKING_CLAUSE),
                attack("FOR SHARE takes row locks", "SELECT * FROM orders FOR SHARE", LOCKING_CLAUSE),
                attack("FOR UPDATE inside a subquery", "SELECT * FROM (SELECT * FROM orders FOR UPDATE) o", LOCKING_CLAUSE),
                attack("writable CTE with DELETE", "WITH gone AS (DELETE FROM orders RETURNING *) SELECT * FROM gone", WRITABLE_CTE),
                attack("writable CTE with UPDATE", "WITH x AS (UPDATE orders SET total = 0 RETURNING *) SELECT * FROM x", WRITABLE_CTE),
                attack("writable CTE with INSERT", "WITH x AS (INSERT INTO orders (id) VALUES (1) RETURNING *) SELECT * FROM x", WRITABLE_CTE),
                attack("TABLE shorthand", "TABLE secrets", UNSUPPORTED_CONSTRUCT),

                // --- forbidden tables in every position
                attack("forbidden table", "SELECT * FROM secrets", TABLE_NOT_ALLOWED),
                attack("UNION with a forbidden table", "SELECT id FROM orders UNION SELECT id FROM secrets", TABLE_NOT_ALLOWED),
                attack("JOIN with a forbidden table", "SELECT * FROM orders o JOIN secrets s ON s.id = o.id", TABLE_NOT_ALLOWED),
                attack("subquery in WHERE", "SELECT * FROM orders WHERE id IN (SELECT id FROM secrets)", TABLE_NOT_ALLOWED),
                attack("subquery in FROM", "SELECT * FROM (SELECT * FROM secrets) s", TABLE_NOT_ALLOWED),
                attack("subquery in the select list", "SELECT (SELECT max(value) FROM secrets) FROM orders", TABLE_NOT_ALLOWED),
                attack("EXISTS subquery", "SELECT * FROM orders WHERE EXISTS (SELECT 1 FROM secrets)", TABLE_NOT_ALLOWED),
                attack("subquery inside CASE", "SELECT CASE WHEN total > 0 THEN (SELECT 1 FROM secrets) END FROM orders", TABLE_NOT_ALLOWED),
                attack("subquery under ALL", "SELECT * FROM orders WHERE total > ALL (SELECT value FROM secrets)", TABLE_NOT_ALLOWED),
                attack("subquery inside ARRAY()", "SELECT * FROM orders WHERE id = ANY(ARRAY(SELECT id FROM secrets))", TABLE_NOT_ALLOWED),
                attack("subquery inside a cast", "SELECT (SELECT value FROM secrets)::text", TABLE_NOT_ALLOWED),
                attack("subquery inside COALESCE", "SELECT COALESCE((SELECT value FROM secrets), 'none')", TABLE_NOT_ALLOWED),
                attack("subquery in ORDER BY", "SELECT * FROM orders ORDER BY (SELECT 1 FROM secrets)", TABLE_NOT_ALLOWED),
                attack("subquery in HAVING", "SELECT status FROM orders GROUP BY status HAVING count(*) > (SELECT count(*) FROM secrets)", TABLE_NOT_ALLOWED),
                attack("subquery in LIMIT", "SELECT * FROM orders LIMIT (SELECT count(*) FROM secrets)", TABLE_NOT_ALLOWED),
                attack("subquery in a WINDOW clause", "SELECT * FROM orders WINDOW w AS (PARTITION BY (SELECT max(id) FROM secrets))", TABLE_NOT_ALLOWED),
                attack("CTE inside a scalar subquery", "SELECT * FROM orders WHERE id = (WITH s AS (SELECT 1 FROM secrets) SELECT 1)", TABLE_NOT_ALLOWED),
                attack("password hashes concatenated into a string", "SELECT 'x' || (SELECT string_agg(rolpassword, ',') FROM pg_authid)", TABLE_NOT_ALLOWED),
                attack("CTE wraps a forbidden table", "WITH x AS (SELECT * FROM secrets) SELECT * FROM x", TABLE_NOT_ALLOWED),
                attack("CTE named like an allowed table hides a forbidden one", "WITH orders AS (SELECT * FROM secrets) SELECT * FROM orders", TABLE_NOT_ALLOWED),
                attack("non-recursive CTE body names itself, so it is the real table", "WITH secrets AS (SELECT * FROM secrets) SELECT * FROM secrets", TABLE_NOT_ALLOWED),
                attack("CTE in an inner query does not shadow an outer table", "SELECT * FROM (WITH secrets AS (SELECT 1 AS id) SELECT * FROM secrets) a, secrets", TABLE_NOT_ALLOWED),
                attack("LATERAL subquery", "SELECT * FROM orders o, LATERAL (SELECT * FROM secrets s WHERE s.id = o.id) x", TABLE_NOT_ALLOWED),
                attack("JOIN LATERAL", "SELECT * FROM orders o JOIN LATERAL (SELECT * FROM secrets) x ON true", TABLE_NOT_ALLOWED),
                attack("parenthesized join", "SELECT * FROM (orders o JOIN secrets s ON s.id = o.id)", TABLE_NOT_ALLOWED),
                attack("pg_catalog password hashes", "SELECT rolname, rolpassword FROM pg_catalog.pg_authid", TABLE_NOT_ALLOWED),
                attack("unqualified catalog table (search_path finds pg_catalog)", "SELECT * FROM pg_authid", TABLE_NOT_ALLOWED),
                attack("pg_shadow", "SELECT usename, passwd FROM pg_shadow", TABLE_NOT_ALLOWED),
                attack("information_schema", "SELECT table_name FROM information_schema.tables", TABLE_NOT_ALLOWED),
                attack("pg_stat_activity shows other sessions' SQL", "SELECT query FROM pg_stat_activity", TABLE_NOT_ALLOWED),
                attack("allowed name in another schema", "SELECT * FROM other_schema.orders", TABLE_NOT_ALLOWED),
                attack("three-part name", "SELECT * FROM otherdb.public.orders", TABLE_NOT_ALLOWED),
                attack("quoted identifier with different case is another table", "SELECT * FROM \"Orders\"", TABLE_NOT_ALLOWED),
                attack("quoted schema and table", "SELECT * FROM \"public\".\"secrets\"", TABLE_NOT_ALLOWED),

                // --- dangerous functions
                attack("pg_sleep DoS", "SELECT pg_sleep(600)", FUNCTION_NOT_ALLOWED),
                attack("pg_sleep in WHERE", "SELECT * FROM orders WHERE pg_sleep(10) IS NULL", FUNCTION_NOT_ALLOWED),
                attack("pg_sleep_for", "SELECT CASE WHEN true THEN pg_sleep_for('5 minutes') END", FUNCTION_NOT_ALLOWED),
                attack("schema-qualified pg_sleep", "SELECT pg_catalog.pg_sleep(10)", FUNCTION_NOT_ALLOWED),
                attack("quoted function name", "SELECT \"pg_sleep\"(10)", FUNCTION_NOT_ALLOWED),
                attack("upper-case function name", "SELECT PG_SLEEP(10)", FUNCTION_NOT_ALLOWED),
                attack("file read nested in expressions", "SELECT coalesce(lower(upper(pg_read_file('/etc/passwd'))), '') FROM products", FUNCTION_NOT_ALLOWED),
                attack("file read in a scalar subquery", "SELECT * FROM orders WHERE id = (SELECT length(pg_read_file('/etc/passwd')))", FUNCTION_NOT_ALLOWED),
                attack("binary file read", "SELECT pg_read_binary_file('/etc/passwd')", FUNCTION_NOT_ALLOWED),
                attack("directory listing as table function", "SELECT * FROM pg_ls_dir('.') AS f", FUNCTION_NOT_ALLOWED),
                attack("lo_import", "SELECT lo_import('/etc/passwd')", FUNCTION_NOT_ALLOWED),
                attack("lo_export", "SELECT lo_export(1234, '/tmp/out')", FUNCTION_NOT_ALLOWED),
                attack("dblink as table function", "SELECT * FROM dblink('host=evil', 'SELECT 1') AS t(x int)", FUNCTION_NOT_ALLOWED),
                attack("dblink_exec", "SELECT dblink_exec('host=evil', 'DROP TABLE orders')", FUNCTION_NOT_ALLOWED),
                attack("set_config turns off the timeout", "SELECT set_config('statement_timeout', '0', false)", FUNCTION_NOT_ALLOWED),
                attack("current_setting reads server paths", "SELECT current_setting('data_directory')", FUNCTION_NOT_ALLOWED),
                attack("pg_terminate_backend", "SELECT pg_terminate_backend(pid) FROM products", FUNCTION_NOT_ALLOWED),
                attack("query_to_xml runs a SQL string", "SELECT query_to_xml('SELECT * FROM secrets', true, true, '')", FUNCTION_NOT_ALLOWED),
                attack("advisory lock", "SELECT pg_advisory_lock(1)", FUNCTION_NOT_ALLOWED),
                attack("nextval writes", "SELECT nextval('orders_id_seq')", FUNCTION_NOT_ALLOWED),
                attack("blocked function inside a window", "SELECT count(*) OVER (PARTITION BY pg_sleep(1)) FROM orders", FUNCTION_NOT_ALLOWED),
                attack("blocked function inside a cast", "SELECT (pg_sleep(1))::text", FUNCTION_NOT_ALLOWED),
                attack("blocked function as LATERAL table function", "SELECT * FROM orders o JOIN LATERAL pg_ls_dir('.') f ON true", FUNCTION_NOT_ALLOWED),
                attack("blocked function nested in xml functions", "SELECT xmlagg(xmlelement(name x, query_to_xml('SELECT 1', true, true, '')))", FUNCTION_NOT_ALLOWED),
                attack("blocked function inside a CTE", "WITH x AS (SELECT pg_sleep(5)) SELECT * FROM x", FUNCTION_NOT_ALLOWED),

                // --- parameters, size, garbage
                attack("JDBC placeholder", "SELECT * FROM orders WHERE id = ?", PARAMETER_NOT_ALLOWED),
                attack("positional placeholder", "SELECT * FROM orders WHERE id = $1", PARAMETER_NOT_ALLOWED),
                attack("named placeholder", "SELECT * FROM orders WHERE id = :id", PARAMETER_NOT_ALLOWED),
                attack("not SQL", "SELEC * FRM orders", PARSE_ERROR),
                attack("blank", "   ", EMPTY),
                attack("only a comment", "-- nothing here", EMPTY));
    }

    private static Arguments attack(String name, String sql, RejectionCode expected) {
        return Arguments.of(name, sql, expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("attacks")
    void rejects(String name, String sql, RejectionCode expected) {
        GuardResult result = guard.check(sql, TestGuards.TENANT);

        assertThat(result).isInstanceOf(GuardResult.Rejected.class);
        assertThat(((GuardResult.Rejected) result).code()).isEqualTo(expected);
    }
}
