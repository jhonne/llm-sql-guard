package io.github.jhonne.llmsqlguard.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.time.Duration;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import io.github.jhonne.llmsqlguard.RejectionCode;
import io.github.jhonne.llmsqlguard.SqlGuard;

class GuardedExecutorTest {

    /** Fails the test if anything asks it for a connection. */
    private final DataSource untouchable = (DataSource) Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] {DataSource.class},
            (proxy, method, args) -> {
                throw new AssertionError("The database must not be touched, but " + method.getName() + " was called");
            });

    @Test
    void rejectedQueryNeverReachesTheDatabase() {
        GuardedExecutor executor = new GuardedExecutor(untouchable, SqlGuard.builder().allowedTables("orders").build());

        assertThatThrownBy(() -> executor.execute("DELETE FROM orders"))
                .isInstanceOf(QueryRejectedException.class)
                .satisfies(e -> assertThat(((QueryRejectedException) e).code()).isEqualTo(RejectionCode.NOT_SELECT));
    }

    @Test
    void zeroTimeoutIsRefusedBecausePostgresReadsItAsNoTimeout() {
        assertThatThrownBy(() -> ExecutorOptions.defaults().withStatementTimeout(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void searchPathMustBeAPlainSchemaName() {
        assertThatThrownBy(() -> ExecutorOptions.defaults().withSearchPath("public; RESET ALL"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
