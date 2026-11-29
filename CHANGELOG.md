# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses
[Semantic Versioning](https://semver.org/).

## [0.1.0] - Unreleased

First version. PostgreSQL only.

### Added
- `llm-sql-guard-core`: `SqlGuard`, which parses SQL with JSqlParser and accepts a single SELECT
  (CTEs allowed). Rejects DML, DDL, `SELECT INTO`, locking clauses, writable CTEs, multiple
  statements and bind parameters in the input.
- Table allowlist that resolves aliases, CTE names (with PostgreSQL scoping rules), subqueries,
  joins, `UNION` branches, `LATERAL` and schema-qualified or quoted names.
- Optional column allowlist per table.
- Blocked-function list with a PostgreSQL default (file access, large objects, dblink, sleep,
  backend control, settings, replication, SQL-in-a-string functions); extensible.
- Scope filter injected into the syntax tree (`<alias>.<column> = ?`) in every query block that
  reads a scoped table, including CTEs, subqueries and `UNION` branches. SQL is re-rendered from
  the tree.
- LIMIT added to the outermost query, or lowered to the cap.
- A second, independent traversal (JSqlParser's `TablesNamesFinder`) that must agree with the
  main one, plus a text check for blocked function names in the rendered SQL.
- `llm-sql-guard-jdbc`: `GuardedExecutor`, which runs accepted SQL in a read-only transaction
  with `SET LOCAL statement_timeout`, `SET LOCAL search_path`, `setMaxRows` and a fetch size,
  binds the scope parameters and reports truncation.
- `llm-sql-guard-spring-boot-starter`: auto-configuration and `llm-sql-guard.*` properties for
  Spring Boot 3.x, with an optional dedicated `llmSqlGuardDataSource`.
- `examples`: a small Spring Boot app with a Docker Compose file and a least-privilege role.
- Attack corpus (88 cases), legitimate-query corpus with exact expected rewrites, and Testcontainers
  integration tests for read-only, timeout, row cap, tenant isolation and database permissions.
