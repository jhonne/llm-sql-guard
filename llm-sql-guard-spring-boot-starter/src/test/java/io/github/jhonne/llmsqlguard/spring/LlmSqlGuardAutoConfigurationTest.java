package io.github.jhonne.llmsqlguard.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.github.jhonne.llmsqlguard.GuardResult;
import io.github.jhonne.llmsqlguard.SqlGuard;
import io.github.jhonne.llmsqlguard.SqlValidator;
import io.github.jhonne.llmsqlguard.jdbc.GuardedExecutor;
import io.github.jhonne.llmsqlguard.jdbc.QueryExecutionException;

class LlmSqlGuardAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(LlmSqlGuardAutoConfiguration.class));

    @Test
    void bindsPropertiesIntoTheGuard() {
        runner.withPropertyValues(
                        "llm-sql-guard.allowed-tables=products",
                        "llm-sql-guard.scoped-tables=orders",
                        "llm-sql-guard.scope-column=company_id",
                        "llm-sql-guard.max-rows=10",
                        "llm-sql-guard.blocked-functions=expensive_*",
                        "llm-sql-guard.allowed-columns.products=id,name")
                .run(context -> {
                    SqlGuard guard = context.getBean(SqlGuard.class);

                    GuardResult.Accepted accepted = (GuardResult.Accepted) guard.check("SELECT id FROM orders", 42);
                    assertThat(accepted.sql()).isEqualTo("SELECT id FROM orders WHERE orders.company_id = ? LIMIT 11");
                    assertThat(guard.check("SELECT expensive_report() FROM products").isAccepted()).isFalse();
                    assertThat(guard.check("SELECT price FROM products").isAccepted()).isFalse();
                    assertThat(guard.check("SELECT name FROM products").isAccepted()).isTrue();
                    assertThat(guard.check("SELECT * FROM secrets").isAccepted()).isFalse();
                });
    }

    @Test
    void noExecutorWithoutADataSource() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(SqlGuard.class);
            assertThat(context).doesNotHaveBean(GuardedExecutor.class);
        });
    }

    @Test
    void executorWhenADataSourceExists() {
        runner.withBean(DataSource.class, () -> failingDataSource("primary"))
                .run(context -> assertThat(context).hasSingleBean(GuardedExecutor.class));
    }

    @Test
    void dedicatedDataSourceWinsOverThePrimaryOne() {
        runner.withPropertyValues("llm-sql-guard.allowed-tables=products")
                .withBean("dataSource", DataSource.class, () -> failingDataSource("primary"))
                .withBean(LlmSqlGuardAutoConfiguration.DATA_SOURCE_BEAN, DataSource.class, () -> failingDataSource("dedicated"))
                .run(context -> {
                    GuardedExecutor executor = context.getBean(GuardedExecutor.class);

                    assertThatThrownBy(() -> executor.execute("SELECT id FROM products"))
                            .isInstanceOf(QueryExecutionException.class)
                            .hasRootCauseMessage("dedicated");
                });
    }

    @Test
    void ownValidatorReplacesTheGuard() {
        SqlValidator custom = (sql, scope) -> new GuardResult.Rejected(io.github.jhonne.llmsqlguard.RejectionCode.NOT_SELECT, "custom");
        runner.withBean(SqlValidator.class, () -> custom)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(SqlGuard.class);
                    assertThat(context.getBean(SqlValidator.class)).isSameAs(custom);
                });
    }

    /** A DataSource whose getConnection fails with its own name, so the test can tell which one was used. */
    private static DataSource failingDataSource(String name) {
        return (DataSource) Proxy.newProxyInstance(LlmSqlGuardAutoConfigurationTest.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) {
                        throw new SQLException(name, "08001");
                    }
                    if (method.getName().equals("toString")) {
                        return name;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
