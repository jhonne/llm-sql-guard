package io.github.jhonne.llmsqlguard;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ColumnAllowlistTest {

    private final SqlGuard guard = SqlGuard.builder()
            .allowedTables("customers", "products")
            .allowedColumns("customers", List.of("id", "name", "city"))
            .build();

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, name FROM customers",
            "SELECT c.id, c.city FROM customers c ORDER BY c.name",
            "SELECT count(*) FROM customers",
            "SELECT city, count(*) AS total FROM customers GROUP BY city ORDER BY total DESC",
            "SELECT p.* FROM products p JOIN customers c ON c.id = p.id",
            "SELECT x.name FROM (SELECT name FROM customers) x"
    })
    void allowsListedColumns(String sql) {
        assertThat(guard.check(sql).isAccepted()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT email FROM customers",
            "SELECT c.email FROM customers c",
            "SELECT * FROM customers",
            "SELECT c.* FROM customers c",
            "SELECT c FROM customers c",
            "SELECT row_to_json(c) FROM customers c",
            "SELECT id FROM customers WHERE email LIKE '%@example.com'",
            "SELECT x.email FROM (SELECT email FROM customers) x",
            "SELECT id FROM products p WHERE EXISTS (SELECT 1 FROM customers c WHERE c.email = 'a@b.c')",
            "SELECT id FROM customers ORDER BY birth_date"
    })
    void rejectsOtherColumns(String sql) {
        GuardResult result = guard.check(sql);

        assertThat(result).isInstanceOf(GuardResult.Rejected.class);
        assertThat(((GuardResult.Rejected) result).code()).isEqualTo(RejectionCode.COLUMN_NOT_ALLOWED);
    }
}
