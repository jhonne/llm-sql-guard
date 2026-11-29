package io.github.jhonne.llmsqlguard.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.jhonne.llmsqlguard.GuardResult;
import io.github.jhonne.llmsqlguard.SqlValidator;

/** One PostgreSQL container for all integration tests in this module. */
final class PostgresSupport {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withInitScript("schema.sql");

    static {
        POSTGRES.start();
    }

    /** Owner of the tables. Used for setup and for checking what really happened. */
    static DataSource adminDataSource() {
        return dataSource(POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** The least-privilege role from schema.sql. */
    static DataSource readerDataSource() {
        return dataSource("llm_reader", "reader");
    }

    /** A validator that accepts anything unchanged: stands in for a guard with a bug. */
    static SqlValidator acceptEverything() {
        return (sql, scope) -> new GuardResult.Accepted(sql, java.util.List.of(), java.util.Set.of());
    }

    static long count(String sql) throws SQLException {
        try (Connection c = adminDataSource().getConnection(); Statement s = c.createStatement();
             var rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static DataSource dataSource(String user, String password) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(POSTGRES.getJdbcUrl());
        ds.setUser(user);
        ds.setPassword(password);
        return ds;
    }

    private PostgresSupport() {
    }
}
