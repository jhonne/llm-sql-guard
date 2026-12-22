# llm-sql-guard

A Java library that checks and restricts SQL written by an LLM before it reaches a PostgreSQL
database. It accepts one read-only SELECT over the tables you allow, adds your tenant (or user)
filter to the query's syntax tree, caps the rows, and runs the result in a read-only transaction
with a short timeout.

Status: 0.1.0, not released yet. PostgreSQL only. Java 21. Not on Maven Central.

## Why

If an LLM writes SQL from a user's question, that SQL is untrusted input. The model can be steered
by the user ("ignore the tenant filter"), by data it reads, or it can simply be wrong. Asking the
model nicely to "only write SELECTs on the orders table" is not a control. Something outside the
model has to decide what runs.

## Where this comes from

The approach is a Java port of a layered SQL executor I built for a Python system that runs in
production: parse the SQL in the target dialect (sqlglot there), allow only SELECT, check tables
against an allowlist, block dangerous functions, and enforce row and time limits. This Java library
is new; it has its own tests (listed below) but no production history yet.

Three ideas came from people who commented on a post about that executor, and are now part of the
design (see [Credits](#credits)): inject the scope filter into the syntax tree, force the database
session read-only with a short timeout and a row cap, and treat database permissions as the last
barrier.

## The layers, in order

`SqlGuard` (module `llm-sql-guard-core`):

1. **Size.** Input longer than `maxSqlLength` is rejected before parsing.
2. **Parse.** JSqlParser reads the input. Anything it cannot parse is rejected. Comments are
   dropped by the parser, so they cannot hide anything in the output.
3. **One statement.** `SELECT 1; DROP TABLE x` is two statements and is rejected.
4. **SELECT only.** INSERT, UPDATE, DELETE, DDL, SET, COPY and the rest are rejected. So are
   `SELECT ... INTO`, `FOR UPDATE` / `FOR SHARE` (at any depth) and writable CTEs
   (`WITH x AS (DELETE ... RETURNING *)`).
5. **Tables.** Every table reference must be on the allowlist. Names are resolved the way
   PostgreSQL does it: aliases, CTE names with their real scoping rules (a CTE only shadows a table
   where PostgreSQL says it does), subqueries in FROM, WHERE and the select list, joins, `UNION`
   branches, `LATERAL`, schema-qualified names, unquoted names folded to lower case, quoted names
   kept as written. A CTE cannot hide a forbidden table, because its body is checked like any
   other query.
6. **Columns (optional).** Per-table column allowlist. `SELECT *`, `t.*` and whole-row references
   (`SELECT c FROM customers c`) are rejected on restricted tables.
7. **Functions.** Blocked functions are rejected wherever they appear, including nested in
   expressions, casts, window clauses and table functions in FROM.
8. **No bind parameters in the input.** `?`, `$1` and `:name` are rejected. Only the guard adds
   parameters.
9. **Cross-check.** A second, independent traversal (JSqlParser's `TablesNamesFinder`) runs over
   the same tree. Every table it finds must have been checked by the main walker, and no function
   it finds may be blocked. If they disagree, the query is rejected. During development this caught
   a real gap: the main walker did not visit subqueries under `> ALL (...)`, and the cross-check
   rejected those queries until the walker was fixed.
10. **Scope filter.** For each configured scoped table, `<alias>.<column> = ?` is added to every
    query block that reads it: the outer query, CTE bodies, subqueries, `UNION` branches, `LATERAL`.
    For a table on the right side of `LEFT JOIN ... ON` it goes into `ON` so the join keeps its
    meaning; elsewhere, including `LEFT JOIN ... USING`, it goes into `WHERE`, with the existing
    condition in parentheses (see the note on outer joins under limitations). The value is returned as a bind
    parameter, never written into the SQL.
11. **LIMIT.** Added to the outermost query, or lowered to the cap. A computed limit becomes
    `LEAST(expr, cap)`.
12. **Render.** The SQL you run is re-rendered from the checked tree, then parsed once more to make
    sure it is still a single SELECT. A last text scan looks for blocked function names in it.

`GuardedExecutor` (module `llm-sql-guard-jdbc`), for what the guard accepted:

13. Connection set read-only, work done in a `READ ONLY` transaction that is always rolled back.
14. `SET LOCAL statement_timeout`, so the server cancels slow queries.
15. `SET LOCAL search_path` to the guard's default schema, so unqualified names resolve where the
    guard assumed they would.
16. `setMaxRows` and a fetch size, so the driver never reads more than the cap.

Outside the library:

17. **Database permissions.** Connect with a role that can only SELECT the allowed tables. This is
    the barrier that still holds when every layer above is wrong.

## Quick start

The library is not on Maven Central yet. Build it locally with `./mvnw install`, then:

```xml
<dependency>
    <groupId>io.github.jhonne</groupId>
    <artifactId>llm-sql-guard-jdbc</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

### Plain Java

```java
SqlGuard guard = SqlGuard.builder()
        .allowedTables("products", "categories")   // shared tables
        .scopedTables("orders", "customers")         // always filtered by tenant
        .scopeColumn("tenant_id")
        .maxRows(201)                                // see the note on truncation below
        .build();

GuardResult result = guard.check(sqlFromTheModel, currentTenantId);
switch (result) {
    case GuardResult.Accepted ok -> {
        // ok.sql():        SELECT ... WHERE orders.tenant_id = ? LIMIT 201
        // ok.parameters(): [currentTenantId]
    }
    case GuardResult.Rejected no -> log.warn("LLM query rejected: {}", no.code());
}
```

Or let the executor do both steps:

```java
GuardedExecutor executor = new GuardedExecutor(readOnlyDataSource, guard,
        ExecutorOptions.defaults()
                .withMaxRows(200)
                .withStatementTimeout(Duration.ofSeconds(3)));

QueryResult rows = executor.execute(sqlFromTheModel, currentTenantId);
rows.rows();       // List<Map<String, Object>>
rows.truncated();  // true if there were more than 200 rows
```

`execute` throws `QueryRejectedException` (with a `RejectionCode`) when the guard refuses the query;
nothing is sent to the database in that case. It throws `QueryExecutionException` (with the
SQLState) when the database refuses or fails it.

Truncation: the executor reads one row more than `maxRows` to know whether the result was cut. Set
the guard's `maxRows` one higher than the executor's, as above, or `truncated` can never become
true for queries the guard limited. The Spring Boot starter does this for you.

The scope value must come from your authentication context, never from the model or the request
body.

### Spring Boot 3

```xml
<dependency>
    <groupId>io.github.jhonne</groupId>
    <artifactId>llm-sql-guard-spring-boot-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```yaml
llm-sql-guard:
  allowed-tables: [products, categories]
  scoped-tables: [orders, customers]
  scope-column: tenant_id
  max-rows: 200
  statement-timeout: 3s
  allowed-columns:
    customers: [id, tenant_id, name, city]
  blocked-functions:
    - expensive_report
```

This creates a `SqlGuard` bean and, if a `DataSource` exists, a `GuardedExecutor` bean. If you
define a `DataSource` bean named `llmSqlGuardDataSource`, the executor uses it instead of the
primary one. Point it at the least-privilege role.

The `examples` module is a small Spring Boot app that does this. To try it:

```
docker compose -f examples/compose.yaml up -d
./mvnw install -DskipTests
java -jar examples/target/llm-sql-guard-examples-0.1.0-SNAPSHOT.jar
curl -X POST localhost:8080/query -H 'X-Tenant-Id: 1' -H 'Content-Type: application/json' \
     -d '{"sql": "SELECT id, total FROM orders WHERE tenant_id = 2 OR 1 = 1"}'
```

The last call returns only tenant 1's orders.

## Configuration

| Property (`llm-sql-guard.*`) | Builder / options method | Default | Meaning |
|---|---|---|---|
| `allowed-tables` | `allowedTables(...)` | empty (no table allowed) | Tables or views the query may read, `table` or `schema.table`. |
| `scoped-tables` | `scopedTables(...)`, `scopedTable(table, column)` | empty | Tables that always get `<scope-column> = ?`. Allowed automatically. |
| `scope-column` | `scopeColumn(...)` | `tenant_id` | Column of the scope filter. Must be a plain lower-case identifier. |
| `allowed-columns.<table>` | `allowedColumns(table, cols)` | none | Optional column allowlist per table. |
| `blocked-functions` | `blockFunctions(...)` | PostgreSQL defaults | Added to the defaults. A trailing `*` matches a prefix. |
| `max-rows` | `maxRows(...)` / `withMaxRows(...)` | 1000 | Row cap. The starter sets the guard's LIMIT to `max-rows + 1`. |
| `statement-timeout` | `withStatementTimeout(...)` | 5s | `SET LOCAL statement_timeout`. Zero is refused (it means no timeout in PostgreSQL). |
| `fetch-size` | `withFetchSize(...)` | 100 | JDBC fetch size. |
| `default-schema` | `defaultSchema(...)` / `withSearchPath(...)` | `public` | Schema for unqualified names, also set as `search_path`. |
| `max-sql-length` | `maxSqlLength(...)` | 20000 | Longer input is rejected before parsing. |

## Rejection codes

`EMPTY`, `TOO_LONG`, `PARSE_ERROR`, `MULTIPLE_STATEMENTS`, `NOT_SELECT`, `SELECT_INTO`,
`LOCKING_CLAUSE`, `WRITABLE_CTE`, `TABLE_NOT_ALLOWED`, `COLUMN_NOT_ALLOWED`, `FUNCTION_NOT_ALLOWED`,
`PARAMETER_NOT_ALLOWED`, `SCOPE_VALUE_REQUIRED`, `UNSUPPORTED_CONSTRUCT`.

`check` never throws for bad input. Parser exceptions and unexpected errors become a `Rejected`
result. Messages name the offending table or function but never echo the SQL text.

## Default blocked functions

Names are compared without schema, so `pg_catalog.pg_sleep` is caught too. Many of these already
need superuser or special roles; they are blocked anyway because the application role might have
more rights than you think.

| Group | Functions | Why |
|---|---|---|
| Server files | `pg_read_file`, `pg_read_binary_file`, `pg_stat_file`, `pg_ls_*`, `pg_file_*` | Read or list files on the database server. |
| Large objects | `lo_*` | `lo_import` / `lo_export` read and write server files. |
| Other servers | `dblink*` | Open connections and run SQL elsewhere. |
| Denial of service | `pg_sleep*`, `pg_advisory_*`, `pg_try_advisory_*` | Hold connections or locks. |
| Server control | `pg_terminate_backend`, `pg_cancel_backend`, `pg_signal_backend`, `pg_reload_conf`, `pg_rotate_logfile`, `pg_promote`, `pg_switch_wal`, `pg_create_restore_point`, `pg_backup_start`, `pg_backup_stop`, `pg_stat_reset*`, `pg_stat_get_activity` | Kill other sessions, change server state, see other sessions' SQL. |
| Settings | `set_config`, `current_setting` | Change limits such as `statement_timeout`, or read server paths and settings. |
| Replication | `pg_logical_*`, `pg_create_*_replication_slot`, `pg_drop_replication_slot`, `pg_replication_*`, `pg_copy_*_replication_slot` | A logical slot exposes every change in the database. |
| SQL inside a string | `query_to_xml*`, `table_to_xml*`, `cursor_to_xml*`, `schema_to_xml*`, `database_to_xml*` | Run SQL the guard never parsed, which would bypass the table allowlist. |
| Side effects | `nextval`, `setval`, `pg_notify`, `txid_current`, `pg_current_xact_id` | Write or signal even inside a SELECT. |

`COPY` is a statement, not a function, and is rejected as not a SELECT.

## Database setup (the last barrier)

```sql
CREATE ROLE llm_reader LOGIN PASSWORD '...';
GRANT USAGE ON SCHEMA public TO llm_reader;
GRANT SELECT ON orders, customers, products TO llm_reader;
-- nothing else: no INSERT/UPDATE/DELETE, no other tables, no pg_read_server_files
```

`LastBarrierIT` uses a validator that accepts everything and shows that this role alone refuses
forbidden tables (`42501`), server file reads and writes. If you can, also enable row-level
security on scoped tables, so tenant isolation does not depend on the guard either.

## Threat model and limitations

What it is for: reducing what an LLM-generated query can do, with several independent layers, so a
single mistake (in the model, the prompt or this library) does not become a data leak.

What it is not:

- **Not a replacement for least privilege.** The guard is a parser-based filter, and parsers can be
  wrong or disagree with PostgreSQL on an edge case. That is why the database role is the last
  barrier and why the executor forces read-only and a timeout regardless of what the guard said.
- **PostgreSQL only.** Other dialects are not supported in 0.1.
- **A blocklist is never complete.** Functions you or your extensions define are not blocked
  unless you add them. A `SECURITY DEFINER` function runs with its owner's rights. An allowed view
  exposes whatever the view reads.
- **The LIMIT applies to the outer query.** An expensive inner query or `generate_series` with a
  huge range is stopped by the statement timeout, not by the row cap.
- **Scope covers only the tables you mark as scoped.** Allowed tables that are not scoped are
  shared by everyone.
- **Outer joins:** only a scoped table directly on the right of `LEFT JOIN ... ON` gets its filter in
  `ON`. On the null-supplying side of `LEFT JOIN ... USING`, `NATURAL LEFT JOIN`, `RIGHT JOIN`,
  `FULL JOIN`, or a join inside parentheses, the filter goes into `WHERE`, which can drop unmatched
  rows. That is safe (nothing leaks) but changes the result without an error. Reading the scoped
  table through a subquery avoids it: `LEFT JOIN (SELECT * FROM orders) o USING (id)` is filtered
  inside the subquery.
- **Column allowlist:** an unqualified column must be allowed in every column-restricted table in
  scope, so some valid queries are rejected until the column is qualified.
- **Fails closed on what it does not understand.** Known false positives: PostgreSQL escape strings
  with a backslash-escaped quote (`E'O\'Brien'`) do not parse in JSqlParser 5.4, and the
  `TABLE name` shorthand is rejected. Both are in `KnownLimitationsTest` as `@Disabled` tests.
- **Result maps are keyed by column label.** Two columns with the same label (`o.id`, `c.id`)
  collapse into one key; alias them.

## Logging

The library never logs SQL text at INFO or above, because queries can contain personal data. The
executor logs the rejection code and the SQLState at DEBUG, and the SQL only at TRACE (through
`System.Logger`). `QueryExecutionException` messages contain only the SQLState; the driver's
exception is kept as the cause because its text can include values. Be careful with your own
logging of the model's output too.

## Building

```
./mvnw verify
```

Integration tests start PostgreSQL 16 with Testcontainers, so Docker must be running.

Tests in 0.1: an attack corpus of 88 cases and 35 legitimate queries with their exact rewritten SQL
(core), column allowlist and configuration tests, and integration tests against PostgreSQL for
read-only enforcement, timeout, row cap, tenant isolation and database permissions.

## Credits

- **Cainã Bortotti** pointed out that the validation layer can fail, so the database user's
  permissions (read-only, only the allowed tables) must be the last barrier. That is layer 17 and
  `LastBarrierIT`.
- **Carlos Eduardo da Silva** suggested injecting the mandatory scope filter directly into the
  syntax tree, also inside CTEs and subqueries, and re-rendering the SQL from the tree instead of
  concatenating strings (layer 10). He also suggested forcing the session read-only with a short
  statement timeout and a row cap (layers 13 to 16).

Thank you both.

## License

MIT. See [LICENSE](LICENSE).

---

## Em português

`llm-sql-guard` é uma biblioteca Java que valida e restringe o SQL gerado por um LLM antes de ele
chegar ao PostgreSQL. Aceita um único SELECT sobre as tabelas liberadas, injeta o filtro de tenant
(ou de usuário) na árvore sintática da consulta, limita as linhas e executa em transação somente
leitura com timeout curto.

**Por quê.** SQL escrito por um modelo é entrada não confiável. O modelo pode ser induzido pelo
usuário, pelos dados que lê, ou simplesmente errar. Pedir ao modelo que "só faça SELECT" não é
controle; quem decide o que roda precisa estar fora dele.

**De onde vem.** É a versão Java de um executor em camadas que construí para um sistema em Python
que está em produção (lá com sqlglot). A biblioteca Java é nova: tem os próprios testes, mas ainda
não roda em produção.

**Camadas, em ordem:** tamanho; parse; uma instrução só; só SELECT (sem `SELECT INTO`,
`FOR UPDATE`, CTE de escrita); allowlist de tabelas resolvendo alias, CTE, subconsulta, join,
`UNION`, `LATERAL` e nomes com schema ou entre aspas; allowlist opcional de colunas; funções
bloqueadas; nenhum parâmetro vindo da entrada; verificação cruzada com uma segunda travessia
independente; filtro de escopo injetado em todo bloco que lê tabela com escopo (inclusive dentro
de CTE, subconsulta e `UNION`), sempre como parâmetro; `LIMIT` imposto ou reduzido; SQL
recompilado da árvore. No executor JDBC: conexão e transação somente leitura, sempre com rollback,
`SET LOCAL statement_timeout`, `SET LOCAL search_path` e teto de linhas no driver. Fora da
biblioteca: o usuário do banco só com SELECT nas tabelas liberadas, que é a última barreira.

**Uso rápido:** veja os exemplos em Java puro e Spring Boot acima. O valor do escopo deve vir da
autenticação, nunca do modelo nem do corpo da requisição.

**Limitações:** validação por parser pode errar, por isso as permissões do banco são a última
barreira; só PostgreSQL; lista de funções bloqueadas nunca é completa; o `LIMIT` vale para a
consulta externa (o timeout cuida do resto); só as tabelas marcadas como escopadas recebem o
filtro; tabela escopada no lado opcional de `LEFT JOIN` com `USING`,
`NATURAL LEFT JOIN`, `RIGHT JOIN`, `FULL JOIN` ou join entre parênteses recebe o filtro no `WHERE`, o
que pode eliminar linhas sem par (não vaza nada, mas muda o resultado); a
biblioteca rejeita o que não entende (por exemplo `E'O\'Brien'` e `TABLE nome`). Não substitui o
princípio do menor privilégio.

**Logs:** o texto do SQL nunca é registrado em INFO ou acima, porque consultas podem conter dados
pessoais.

**Créditos:** a **Cainã Bortotti**, pela ideia de tratar as permissões do usuário do banco como
última barreira, já que a camada de validação pode falhar; e a **Carlos Eduardo da Silva**, pelas
ideias de injetar o filtro de escopo direto na árvore (também em CTE e subconsulta), recompilando o
SQL em vez de concatenar texto, e de forçar a sessão somente leitura com timeout curto e teto de
linhas. Obrigado aos dois.
