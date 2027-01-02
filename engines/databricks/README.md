# AccessFlow Databricks SQL Query Engine

The on-demand Databricks SQL warehouse engine plugin (issue AF-629, the first `WAREHOUSE` engine).
Implements the backend's `core.api.QueryEngine` SPI for **Databricks SQL** (the Spark SQL family)
and ships as a **self-contained shaded JAR** (`accessflow-engine-databricks-<version>-all.jar`).
The backend resolves it through the connector catalog exactly like a JDBC driver JAR — download
from the URL pinned in [`connectors/databricks/connector.json`](../../connectors/databricks/connector.json),
SHA-256 verification, cache under `ACCESSFLOW_DRIVER_CACHE`, isolated `URLClassLoader` — and
discovers the engine via `java.util.ServiceLoader` (single provider, `engineId()` → `"databricks"`).

## No vendor SDK, no JDBC driver

The engine talks directly to the [Databricks SQL Statement Execution API](https://docs.databricks.com/api/workspace/statementexecution)
with the JDK `java.net.http.HttpClient`. The Databricks JDBC driver and Java SDK each weigh tens of
megabytes and drag large dependency trees; the Statement Execution API needs nothing beyond HTTPS +
JSON, so the plugin's **only runtime dependency is Jackson** (databind + core + annotations),
relocated to `com.bablsoft.accessflow.engine.databricks.shaded.com.fasterxml.jackson` so it can
never clash with the host's Jackson across the classloader boundary. The shaded JAR stays ~2–3 MB.

## Connection model — workspace host + warehouse path + PAT

- `host` → the **workspace host** (`adb-….azuredatabricks.net`, `dbc-….cloud.databricks.com`);
  the API base URL is `https://<host>`.
- `jdbc_url_override` → **required**: the SQL warehouse's HTTP path, either the bare
  `/sql/1.0/warehouses/<id>` form (last path segment = `warehouse_id`) or a full
  `http(s)://host/sql/1.0/warehouses/<id>` URL, in which case the URL's scheme + authority become
  the base URL (this form is also the stub-server test hook). Anything malformed is rejected with
  `error.databricks.warehouse_path_invalid`.
- `username` is unused for auth; `password_encrypted` → the **personal access token**, decrypted
  via `CredentialDecryptor` only at request-build time and sent as `Authorization: Bearer <PAT>`.
- `database_name` → optional **Unity Catalog catalog**, submitted as the statement's `catalog`
  field and used to qualify introspection queries. Blank ⇒ the warehouse's default catalog.

## Statement Execution API mapping

- **Submit** — `POST /api/2.0/sql/statements` with `wait_timeout` (default `10s`, clamped to the
  API's allowed 5–50 s), `on_wait_timeout=CONTINUE` (hybrid wait: short statements return inline,
  long ones return `PENDING`), `format=JSON_ARRAY`, `disposition` (`INLINE`, or `EXTERNAL_LINKS` on
  the oversize fallback below), and — for SELECTs — `row_limit = maxRows + 1` (the truncation
  sentinel).
- **Poll** — while the state is `PENDING`/`RUNNING`, `GET /api/2.0/sql/statements/{id}` at the
  configured `poll-interval`; the deadline is the host-computed statement timeout measured with the
  host clock.
- **Cancel** — on deadline expiry the engine best-effort
  `POST /api/2.0/sql/statements/{id}/cancel`s the statement, then raises
  `QueryExecutionTimeoutException`.
- **Results** — `INLINE` first: `result.data_array` pages are followed through `next_chunk_index`
  via `GET …/result/chunks/{n}`.
- **Oversized results (AF-633)** — the API caps an `INLINE` result at roughly 25 MiB. Two signals
  say that ceiling was hit: the API rejected the result with a size error, or it succeeded with a
  manifest `truncated` flag the requested `row_limit` cannot explain — either because no
  `row_limit` was sent at all (the unbounded introspection reads) or because fewer rows came back
  than the limit asked for. Either one re-submits the statement **once** with
  `disposition=EXTERNAL_LINKS`, under the *same* host deadline — and only when the statement is
  **side-effect-free** (SELECT, `EXPLAIN COST`, `information_schema`, `SELECT 1`), so a DML or DDL
  statement is never executed twice. The external result is a two-hop read: the authorized
  `GET …/result/chunks/{n}` returns `external_links`, and each link's presigned URL is fetched
  **without** an `Authorization` header, because object stores reject a request that also carries a
  bearer token — the workspace PAT never leaves the Statement Execution API's own host.
  - A presigned URL arrives in a response body, so it is treated as untrusted: absolute, no
    userinfo, and `https` unless it is same-origin with the workspace endpoint (the plain-HTTP
    stub/dev hook). Deliberately **no** private-address or storage-host allow-listing — presigned
    hosts differ per cloud and a Private Link workspace legitimately resolves to RFC1918 — and the
    shared client's `followRedirects(NEVER)` closes the redirect pivot.
  - The URL is never logged, never persisted, and never placed in an error: a chunk failure carries
    only its index and HTTP status, with no cause and no response body attached, because
    `QueryExecutionFailedException.detail()` is stored with the query result.
  - Rows stream until the row cap (`maxRows + 1`, the truncation sentinel) or the engine-side
    `max-result-bytes` backstop, enforced *during* transfer rather than after it, and reported as
    `truncated_reason` `ROW_LIMIT` / `BYTE_LIMIT`.
  - If the fallback itself fails, the inline attempt's own outcome stands: the truncated-but-usable
    result it already produced when the trigger was a truncation, or the original inline error when
    the trigger was a rejection. That is what lets the size heuristic be generous — a false positive
    costs one wasted re-submission and can never downgrade what the caller would otherwise have
    received.
  - `result-disposition` forces either mode outright (`inline` / `external-links`).
- **Errors** — a terminal `FAILED`/`CANCELED`/`CLOSED` state and non-2xx HTTP responses (401/403,
  429, 5xx) surface the verbatim API `message` as the `QueryExecutionFailedException` detail. No
  retry loops — the only re-submission the engine ever performs is the one-shot `EXTERNAL_LINKS`
  fallback above, bounded to a single extra attempt on a side-effect-free statement.
- **DML affected rows** — Databricks returns DML results as a one-row result set with a
  `num_affected_rows` column; the executor parses it when present and reports **0** when the shape
  is absent (older channel versions / DDL), preferring a conservative count over guessing. DDL
  always reports 0.

## Building

The plugin compiles against the backend's plain JAR (`core.api` SPI + DTOs, `provided` scope), so
install the backend first:

```bash
mvn -f ../../backend/pom.xml install -DskipTests   # installs com.bablsoft.accessflow:accessflow (plain jar)
mvn clean verify                                   # unit tests + stub-server ITs + shaded jar
```

The shaded artifact lands at `target/accessflow-engine-databricks-<version>-all.jar`. The
integration tests need **no containers and no Databricks account**: the full SPI is driven against
an in-process `com.sun.net.httpserver.HttpServer` stub of the Statement Execution API
(submit/poll/cancel/chunks, presigned external links and the oversize fallback), which is what the
full-URL `jdbc_url_override` form exists for.

## Versioning and the SHA-256 pin

The plugin has its **own version line**, independent of the application release version —
`release.yml` never bumps it. The build is **reproducible** (`project.build.outputTimestamp` is
fixed), so the shaded JAR's SHA-256 is stable for a given source tree and JDK line, and
`connectors/databricks/connector.json` pins it:

- CI (the `engines` job) rebuilds the JAR and **fails on pin drift**.
- The release workflow re-verifies the pin and publishes the JAR as the asset of its own GitHub
  Release, `engine-databricks-<version>`, where fresh installs download it from.

When you change the engine — or a `core.api` type it compiles against changes bytecode — the loop:

1. Bump `<version>` in `pom.xml` (the JAR is immutable once published at a version).
2. `mvn clean package`, then `shasum -a 256 target/accessflow-engine-databricks-<new>-all.jar`.
3. Update `url`, `fileName`, and `sha256` in `connectors/databricks/connector.json` in the same PR.

## Host ↔ plugin contract

The full engine-author guide is [`docs/15-engine-sdk.md`](../../docs/15-engine-sdk.md). The
Databricks specifics:

- The host hands capabilities to `DatabricksQueryEngine.initialize(QueryEngineContext)`: message
  resolution (`EngineMessages` — the `error.databricks.*` keys live in the host's
  `messages.properties`), credential decryption (`CredentialDecryptor`), the tuning config map
  (from `accessflow.proxy.engines.databricks.*`, AF-418's generic lane: `connect-timeout` — default
  `PT10S` — the HttpClient connect timeout; `wait-timeout` — default `PT10S`, clamped to 5–50 s —
  the API's server-side hybrid wait; `poll-interval` — default `PT1S` — the client-side status-poll
  cadence; `result-disposition` — `auto` (default) / `inline` / `external-links`, unrecognised text
  falling back to `auto`; `max-result-bytes` — default `52428800`, clamped 1 MiB–1 GiB — the byte
  backstop while streaming external chunks; operators set
  `ACCESSFLOW_PROXY_ENGINES_DATABRICKS_<KEY>` env vars), and the host UTC clock.
- The plugin must stay free of Spring, Lombok, and host-internal types; it may use only the
  backend's `core.api` surface plus its own shaded (relocated) Jackson.
- Exceptions cross the boundary as the concrete `core.api` types (`InvalidSqlException`,
  `UnrewritableRowSecurityException`, `QueryExecutionFailedException`,
  `QueryExecutionTimeoutException`, `DatasourceConnectionTestException`).
- The engine holds **no per-datasource state** (every call is a stateless HTTPS request), so
  `evictDatasource` and `shutdown` are no-ops.

## Databricks SQL semantics

- **Classification** — exactly one statement per submission; a keyword classifier over a
  comment/string/backtick-aware tokenizer (the Couchbase/Cassandra pattern). `SELECT` → SELECT;
  `INSERT [INTO|OVERWRITE]` → INSERT; `UPDATE` → UPDATE; `DELETE` → DELETE; `MERGE` → UPDATE;
  `TRUNCATE` and `CREATE`/`ALTER`/`DROP` of `TABLE`/`VIEW`/`SCHEMA`/`DATABASE`/`MATERIALIZED VIEW`
  (incl. `OR REPLACE`) → DDL. A leading `WITH` classifies by the final top-level verb.
  Session/state, ingestion, maintenance, and governance verbs (`USE`, `SET`, `CACHE`, `COPY`,
  `CALL`, `GRANT`, `REVOKE`, `OPTIMIZE`, `VACUUM`, `SHOW`, `DESCRIBE`, `EXPLAIN`, …) and DDL over
  functions / volumes / shares / catalogs / credentials / principals are rejected with HTTP 422;
  anything off-list fails closed the same way. User SQL containing a `?` positional or `:name`
  named parameter marker is rejected (`error.databricks.parameter_marker_forbidden`) — the `::`
  cast shorthand and `:` inside strings/backticks are fine — because named parameters are reserved
  for row security. A colon written straight after a value is the JSON path operator, not a
  marker (`1.0.15`): `raw:store.owner` runs, the field's name is lexed as an identifier whatever
  word it is, and the mask scan follows the path like a dotted one.
- **Tables and grants** — `referencedTables` carries every table after
  FROM / JOIN / INTO / OVERWRITE / UPDATE / MERGE USING / TRUNCATE / the DDL object name,
  normalized (backticks stripped, lowercased, dot-joined; `catalog.schema.table` keeps its
  segments), descending into subselects while skipping CTE names, aliases, `VALUES`, and
  `LATERAL VIEW` — feeding the host's allow-list and permission grants unchanged.
- **Row-level security** — predicates are ANDed into the WHERE clause (spliced before
  `GROUP BY`/`HAVING`/`QUALIFY`/`ORDER`/`SORT`/`CLUSTER`/`DISTRIBUTE BY`/`LIMIT`/`OFFSET` when no
  WHERE exists), values bound as **typed named parameters** `:afp_1 … :afp_n`
  (BOOLEAN/BIGINT/DOUBLE/STRING), never concatenated. Directives match by last-segment table name.
  Supported operators: `=, <>, <, <=, >, >=, IN, NOT IN, IS NULL`. The rewrite **fails closed**
  (HTTP 422) on CTEs, subqueries, JOINs, comma-joins, set operations, `MERGE`, `LATERAL VIEW`,
  `PIVOT` / `UNPIVOT` (the WHERE would filter columns the statement names itself),
  more than one distinct table, or user SQL already containing the literal `:afp_` text; INSERT
  into a policied table is rejected outright; an empty value list is a **fail-closed deny-all** —
  the executor returns an empty result with **zero HTTP calls**. DDL is unaffected (it is governed
  by the DDL permission + approval path).
- **Masking** — post-fetch via the shared `core.api.ColumnMasker`, flat case-insensitive
  column-name matching (Databricks result columns are flat; a qualified ref matches by its last
  segment). Restricted columns without a directive collapse to FULL. `DatabricksMaskScan`
  follows a masked column through the statement; a string in `IDENTIFIER('…')` is read part by
  part (`'profile.ssn'` is a field of `profile`), whichever way it is quoted, and one that is
  not a plain dotted name counts as any column of the row.
- **Masking a field inside a column** (`1.0.14`) — a reference may go on into a `STRUCT`, `MAP`,
  `ARRAY` or `VARIANT` column: `users.profile.ssn` masks the `ssn` field of the value in
  `profile` and leaves the rest of it. The `JSON_ARRAY` format delivers such a value as text;
  `DatabricksJsonPathMasker` follows the path through it as JSON (key names without case, an
  array standing for its elements) and writes it back. Text that opens a document but is not
  strict JSON, and a `STRUCT` / `MAP` / `ARRAY` value in any other form, becomes `***`. Nothing
  in a reference says whether `profile` is a table or a column, so both readings are masked, and
  a column reached only through a path is reported as masked when a value was changed. In the
  statement the column keeps the mask under an alias, `profile.ssn AS x` keeps the policy's
  strategy and `profile.name` is left alone; `profile['…']`, `to_json(profile)`, `explode` over
  it and anything else computed from it is `***`. **Write the table in the reference**: a whole
  row (`to_json(struct(*))`, `SELECT u FROM users u`) and a column renamed by a column list are
  masked only for a table the reference names. Only JSON is followed.
- **Table aliases** (`1.0.14`) — an alias spelled like a word of the `FROM` clause (`version`,
  `timestamp`, `percent`, `seed`, …) is the row it names, so `to_json(struct(version.*))` over a
  masked table is `***`; earlier versions returned that row unmasked.
- **Dry-run (AF-445 / AF-634)** — `dryRun` submits the governed statement (row security spliced,
  named `:afp_n` parameters riding along) behind an engine-synthesized `EXPLAIN COST` prefix
  through the same submit/poll path — planned by Catalyst, never executed, no `row_limit`. The
  single string-column result becomes the raw plan text, and the never-throwing
  `DatabricksExplainCostParser` extracts the optimized logical plan's top-level
  `Statistics(sizeInBytes=…, rowCount=…)` — binary-unit suffixes normalized to raw bytes for
  `QueryDryRunResult.estimatedBytesScanned`, `rowCount` for the row estimate. Catalyst's
  unknown-size sentinel (`8.0 EiB` = `spark.sql.defaultSizeInBytes`) reads as "no estimate",
  and grammar drift degrades to a rawPlan-only result; a server-side rejection of
  `EXPLAIN COST` itself (older DBR channels) surfaces as a translated engine error, same as
  execution. DDL degrades to *unsupported*; a deny-all row-security result short-circuits to a
  0-row/0-byte estimate with zero HTTP calls.
- **Sampling** — `sampleTable` issues `SELECT * FROM \`schema\`.\`table\`` through the same
  governed parse → row-security → masking pipeline.
- **Connection test & introspection** — `testConnection` runs `SELECT 1` through the same client.
  Introspection queries `information_schema.tables` / `.columns` (catalog-qualified when the
  datasource pins one), grouped by `table_schema` into the engine-neutral `DatabaseSchemaView`.
  No primary-key flags in v1.
