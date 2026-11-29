package io.github.jhonne.llmsqlguard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SqlGuardTest {

    private final SqlGuard guard = TestGuards.standard();

    @Test
    void scopedTableWithoutScopeValueIsRejected() {
        GuardResult result = guard.check("SELECT * FROM orders");

        assertThat(result).isEqualTo(new GuardResult.Rejected(RejectionCode.SCOPE_VALUE_REQUIRED,
                "The query reads a scoped table but no scope value was given"));
    }

    @Test
    void sharedTableNeedsNoScopeValue() {
        assertThat(guard.check("SELECT * FROM products").isAccepted()).isTrue();
    }

    @Test
    void nullInputIsRejectedNotThrown() {
        assertThat(guard.check(null)).isInstanceOf(GuardResult.Rejected.class);
    }

    @Test
    void tooLongInputIsRejectedBeforeParsing() {
        SqlGuard small = SqlGuard.builder().allowedTables("products").maxSqlLength(30).build();

        GuardResult result = small.check("SELECT id, name, price FROM products WHERE id > 1");

        assertThat(((GuardResult.Rejected) result).code()).isEqualTo(RejectionCode.TOO_LONG);
    }

    @Test
    void parseErrorMessageDoesNotEchoTheSql() {
        GuardResult result = guard.check("SELECT secret_value FRM customers WHERE ssn = '123'");

        GuardResult.Rejected rejected = (GuardResult.Rejected) result;
        assertThat(rejected.code()).isEqualTo(RejectionCode.PARSE_ERROR);
        assertThat(rejected.message()).doesNotContain("123").doesNotContain("secret_value");
    }

    @Test
    void reportsTheRealTablesRead() {
        GuardResult.Accepted accepted = (GuardResult.Accepted) guard.check(
                "WITH x AS (SELECT * FROM orders) SELECT * FROM x JOIN products p ON p.id = x.product_id", 1);

        assertThat(accepted.tables()).containsExactlyInAnyOrder("public.orders", "public.products");
    }

    @Test
    void scopedTableWithItsOwnColumn() {
        SqlGuard custom = SqlGuard.builder().scopedTable("sales.invoices", "company_id").build();

        GuardResult.Accepted accepted = (GuardResult.Accepted) custom.check("SELECT * FROM sales.invoices i", "acme");

        assertThat(accepted.sql()).isEqualTo("SELECT * FROM sales.invoices i WHERE i.company_id = ? LIMIT 1000");
        assertThat(accepted.parameters()).containsExactly("acme");
    }

    @Test
    void unqualifiedNameUsesTheDefaultSchema() {
        SqlGuard custom = SqlGuard.builder().defaultSchema("app").allowedTables("orders").build();

        assertThat(custom.check("SELECT * FROM orders").isAccepted()).isTrue();
        assertThat(custom.check("SELECT * FROM app.orders").isAccepted()).isTrue();
        assertThat(custom.check("SELECT * FROM public.orders").isAccepted()).isFalse();
    }

    @Test
    void extraBlockedFunctionsAreAddedToTheDefaults() {
        SqlGuard custom = SqlGuard.builder().allowedTables("products").blockFunctions("expensive_*").build();

        assertThat(custom.check("SELECT expensive_report(id) FROM products").isAccepted()).isFalse();
        assertThat(custom.check("SELECT pg_sleep(1)").isAccepted()).isFalse();
        assertThat(custom.check("SELECT upper(name) FROM products").isAccepted()).isTrue();
    }

    @Test
    void emptyAllowlistAllowsNoTable() {
        SqlGuard empty = SqlGuard.builder().build();

        assertThat(empty.check("SELECT * FROM products").isAccepted()).isFalse();
        assertThat(empty.check("SELECT 1").isAccepted()).isTrue();
    }

    @Test
    void scopeColumnMustBeAPlainIdentifier() {
        assertThatThrownBy(() -> SqlGuard.builder().scopedTables("orders").scopeColumn("tenant_id = 1 OR 1").build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void textBackstopIgnoresFunctionNamesInsideStringLiterals() {
        assertThat(guard.check("SELECT * FROM products WHERE name = 'pg_sleep(1)'").isAccepted()).isTrue();
    }
}
