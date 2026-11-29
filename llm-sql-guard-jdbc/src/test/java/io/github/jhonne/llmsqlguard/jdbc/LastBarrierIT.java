package io.github.jhonne.llmsqlguard.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import org.junit.jupiter.api.Test;

/**
 * The validation layer can be wrong. These tests assume it is (they use a validator that accepts
 * everything) and show what is left: a database role that can only SELECT the allowed tables.
 * See schema.sql for the GRANTs.
 */
class LastBarrierIT {

    private final GuardedExecutor unguarded = new GuardedExecutor(PostgresSupport.readerDataSource(),
            PostgresSupport.acceptEverything());

    @Test
    void allowedTableIsReadable() {
        QueryResult result = unguarded.execute("SELECT count(*) AS n FROM orders");

        assertThat(result.rows().get(0).get("n")).isEqualTo(5L);
    }

    @Test
    void forbiddenTableIsRefusedByTheDatabase() {
        assertThatThrownBy(() -> unguarded.execute("SELECT * FROM secrets"))
                .isInstanceOf(QueryExecutionException.class)
                .extracting(e -> ((QueryExecutionException) e).sqlState())
                .isEqualTo("42501"); // insufficient_privilege
    }

    @Test
    void serverFileReadIsRefusedByTheDatabase() {
        assertThatThrownBy(() -> unguarded.execute("SELECT pg_read_file('/etc/passwd')"))
                .isInstanceOf(QueryExecutionException.class)
                .extracting(e -> ((QueryExecutionException) e).sqlState())
                .isEqualTo("42501");
    }

    @Test
    void passwordHashesAreRefusedByTheDatabase() {
        assertThatThrownBy(() -> unguarded.execute("SELECT rolpassword FROM pg_authid"))
                .isInstanceOf(QueryExecutionException.class)
                .extracting(e -> ((QueryExecutionException) e).sqlState())
                .isEqualTo("42501");
    }

    @Test
    void theRoleCannotWriteEvenOutsideAReadOnlyTransaction() throws SQLException {
        try (Connection connection = PostgresSupport.readerDataSource().getConnection();
             Statement statement = connection.createStatement()) {
            assertThatThrownBy(() -> statement.executeUpdate("DELETE FROM orders"))
                    .isInstanceOf(SQLException.class)
                    .extracting(e -> ((SQLException) e).getSQLState())
                    .isEqualTo("42501");
        }
        assertThat(PostgresSupport.count("SELECT count(*) FROM orders")).isEqualTo(5);
    }
}
