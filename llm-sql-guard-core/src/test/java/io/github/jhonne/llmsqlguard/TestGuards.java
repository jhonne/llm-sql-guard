package io.github.jhonne.llmsqlguard;

/** Shared configuration for the core tests. */
final class TestGuards {

    static final Long TENANT = 7L;

    /** orders and customers are scoped by tenant_id; products and categories are shared; nothing else is allowed. */
    static SqlGuard standard() {
        return SqlGuard.builder()
                .allowedTables("products", "categories")
                .scopedTables("orders", "customers")
                .scopeColumn("tenant_id")
                .maxRows(100)
                .build();
    }

    private TestGuards() {
    }
}
