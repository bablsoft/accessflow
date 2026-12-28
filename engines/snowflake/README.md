# AccessFlow Snowflake Query Engine

The on-demand Snowflake engine plugin (issue AF-629). Implements the backend's
`core.api.QueryEngine` SPI for **Snowflake SQL** and ships as a **self-contained shaded JAR**
(`accessflow-engine-snowflake-<version>-all.jar`) bundling the
[Snowflake JDBC driver](https://docs.snowflake.com/en/developer-guide/jdbc/jdbc). The backend
resolves it through the connector catalog exactly like a JDBC driver JAR — download from the URL
pinned in [`connectors/snowflake/connector.json`](../../connectors/snowflake/connector.json),
SHA-256 verification, cache under `ACCESSFLOW_DRIVER_CACHE`, isolated `URLClassLoader` — and
discovers the engine via `java.util.ServiceLoader` (single provider, `engineId()` → `"snowflake"`).

Snowflake is JDBC-accessed but deliberately **engine-managed, not host-pooled JDBC**: the plugin
owns the classifier, row security, masking, and the connection lifecycle (see below), keeping the
warehouse dialect's semantics — `QUALIFY`, `MERGE`, `$$…$$` bodies, stages, tasks — out of the
host's JSqlParser path.

## Connection model — account host, short-lived sessions

- `host` → the **account host** (`<account>.snowflakecomputing.com`); the URL is
  `jdbc:snowflake://<host>`.
- `database_name` → the Snowflake **database** (the `db` connection property).
- `username` → user; `password_encrypted` → **password _or_ key-pair credential**: when the
  decrypted value starts with `-----BEGIN PRIVATE KEY-----` it is parsed as an unencrypted PKCS#8
  PEM (RSA first, EC fallback) and passed as the object-valued `privateKey` property.
- `private_key_passphrase_encrypted` → the passphrase for a **passphrase-protected** PKCS#8 PEM
  (`-----BEGIN ENCRYPTED PRIVATE KEY-----`), decrypted through the same `CredentialDecryptor` as
  the credential (so it accepts `vault:` / `aws:` / `azure:` references too). Missing and wrong
  passphrases are reported separately (`error.snowflake.private_key_passphrase_required` /
  `…_invalid`).

  The encrypted form is opened with **Bouncy Castle**, not `javax.crypto.EncryptedPrivateKeyInfo`:
  SunJCE's PBES2 support is AES-only, so the JDK cannot read a key produced by the command
  Snowflake's own documentation prints (`openssl pkcs8 -topk8 -v2 des3 …`, PBES2 with
  DES-EDE3-CBC). Bouncy Castle is not a new dependency — the Snowflake JDBC driver already bundles
  it under `net.snowflake.client.jdbc.internal.org.bouncycastle`, and this plugin shades that
  driver whole, so it costs no jar growth. The provider is a local instance passed to each builder,
  never registered via `Security.addProvider(...)`. The coupling is to the driver's *internal*
  relocated package: a driver upgrade that changes the prefix breaks this at compile time, which
  is the intended failure mode.
- `jdbc_url_override` → optional **full `jdbc:snowflake://` URL** used verbatim, the place to pin
  `warehouse=…&role=…&schema=…` parameters. Any other scheme is rejected
  (`error.snowflake.invalid_url_override`).
- The driver is instantiated directly (`new SnowflakeDriver()`), never via `DriverManager` — the
  plugin's isolated classloader is invisible to `DriverManager`'s caller checks.

**Per-request connections, no pool, no cache.** Every execute / probe / introspection opens a
fresh connection and closes it (try-with-resources); `evictDatasource` and `shutdown` are no-ops.
Rationale: a warehouse is billed while resumed and an idle pooled session would keep it (and its
session state) alive; AccessFlow's governed traffic is sparse, human-paced, and approval-gated, so
connection setup cost is noise; and a fresh session can never leak `USE`-style state between
requests.

## Building

The plugin compiles against the backend's plain JAR (`core.api` SPI + DTOs, `provided` scope), so
install the backend first:

```bash
mvn -f ../../backend/pom.xml install -DskipTests   # installs com.bablsoft.accessflow:accessflow (plain jar)
mvn clean verify                                   # unit tests + shaded-jar IT + shaded jar
```

The shaded artifact lands at `target/accessflow-engine-snowflake-<version>-all.jar`.

The shade is **whitelisted** to `net.snowflake:snowflake-jdbc` only, with **no relocations**: the
Snowflake driver is itself a self-contained fat jar that already relocates its third-party
dependencies under `net/snowflake/client/jdbc/internal/*`, so nothing can collide across the
classloader boundary. The whitelist also keeps the host's provided Spring tree out of the JAR.

The driver is **trimmed** to keep the JAR under GitHub's 100 MiB per-file limit (the release
publishes it to the `gh-pages` branch): the shade drops the driver's gRPC xDS stack and the
`google-c2p` resolver (`grpc/googleapis`) built on it — only Google Cloud Storage's opt-in
gRPC/DirectPath transport uses them; the driver's GCS stage client uses the HTTP transport — and
the Windows/AIX Netty, Conscrypt and `minicore` natives (`minicore` is optional telemetry, so it is
simply absent there; the `zstd-jni` natives stay). The driver's two gRPC provider files are
replaced by trimmed copies in `src/main/resources/META-INF/services/` (the upstream lists minus the
`grpc.xds.*` and `grpc.googleapis.*` entries). The shaded-jar IT fails if a class's bytecode names
a dropped package by its internal (slash) name, or a listed provider is missing; the two kept
classes that name xDS reflectively (`AltsProtocolNegotiator`, `AdminInterface`) already tolerate
its absence. `check-engine-pins.mjs` fails any engine JAR over 95 MiB.

**Results are fetched as JSON, not Arrow.** `SnowflakeConnectionFactory` sets the session parameter
`JDBC_QUERY_RESULT_FORMAT=JSON` on every connection. The driver's default, Arrow, cannot
initialise its memory allocator unless the JVM was started with
`--add-opens=java.base/java.nio=ALL-UNNAMED`; the backend does not set that flag, so every
statement failed with `Could not initialize class …arrow.memory.RootAllocator` (#1340). Results are
row-capped, so Arrow's large-result throughput is not needed. Do not drop the property without
adding the flag to every way the backend is started.
`SnowflakeResultFormatIT` guards this: it runs the real driver through the connection factory and
probe against a local stub of the Snowflake REST protocol that answers in Arrow unless the login
asked for JSON — including when a `jdbc_url_override` asks for Arrow — so it fails with the
original `RootAllocator` error if the pin is lost.

**No live-database IT.** There is no free Snowflake emulator (LocalStack's Snowflake emulation is
a Pro feature), so the test suite is: exhaustive unit tests for the tokenizer / classifier /
row-security applier / result mapper / settings / key parser / exception translator, executor and
probe/introspector tests against mocked JDBC connections, and the shaded-jar `ServiceLoader` IT
(isolated classloader chain, registration, no host-class leakage).

## Versioning and the SHA-256 pin

The plugin has its **own version line**, independent of the application release version —
`release.yml` never bumps it. The build is **reproducible** (`project.build.outputTimestamp` is
fixed), so the shaded JAR's SHA-256 is stable for a given source tree and JDK line, and
`connectors/snowflake/connector.json` pins it:

- CI (the `engines` job) rebuilds the JAR and **fails on pin drift**.
- The release workflow re-verifies the pin and publishes the JAR to the `gh-pages` branch under
  `engines/`, where fresh installs download it from.

When you change the engine — or a `core.api` type it compiles against changes its bytecode — the
shaded JAR's hash changes. The loop is:

1. Bump `<version>` in `pom.xml` (the JAR is immutable once published at a version).
2. `mvn clean package`, then `shasum -a 256 target/accessflow-engine-snowflake-<new>-all.jar`.
3. Update `url`, `fileName`, and `sha256` in `connectors/snowflake/connector.json` in the same PR.

## Host ↔ plugin contract

The full engine-author guide is [`docs/15-engine-sdk.md`](../../docs/15-engine-sdk.md). The
Snowflake specifics:

- The host hands capabilities to `SnowflakeQueryEngine.initialize(QueryEngineContext)`: message
  resolution (`EngineMessages` — the `error.snowflake.*` keys live in the host's
  `messages.properties`), credential decryption (`CredentialDecryptor`), the tuning config map
  (from `accessflow.proxy.engines.snowflake.*` via the host's generic `EngineConfigProperties`,
  AF-418: keys `login-timeout` — default `PT30S` — and `network-timeout` — default `PT60S`;
  operators set `ACCESSFLOW_PROXY_ENGINES_SNOWFLAKE_<KEY>` env vars), and the host UTC clock.
- The plugin must stay free of Spring, Lombok, and host-internal types; it may use only the
  backend's `core.api` surface plus its own shaded dependencies.
- Exceptions cross the boundary as the concrete `core.api` types (`InvalidSqlException`,
  `UnrewritableRowSecurityException`, `QueryExecutionFailedException`,
  `QueryExecutionTimeoutException`, `DatasourceConnectionTestException`).

## Snowflake SQL semantics

- **Classification** — a keyword classifier over a Snowflake-aware tokenizer (comments, `''` and
  backslash string escapes, `"quoted identifiers"`, opaque `$$…$$` blocks). Exactly one statement
  per submission (single trailing `;` allowed). `SELECT` (incl. a bare parenthesized select) →
  SELECT; `INSERT` → INSERT; `UPDATE` → UPDATE; `DELETE` → DELETE; `MERGE` → UPDATE; `TRUNCATE`
  and `CREATE`/`ALTER`/`DROP` of TABLE / VIEW / SCHEMA / DATABASE (incl. `OR REPLACE`,
  `MATERIALIZED`, `TRANSIENT`/`TEMPORARY`/`TEMP`) → DDL. A leading `WITH` is classified by the
  final top-level verb. Everything else is rejected with HTTP 422 — scripting / session /
  data-movement verbs (`CALL`, `EXECUTE`, `BEGIN`, `DECLARE`, `PUT`, `GET`, `COPY`, `UNLOAD`,
  `USE`, `SHOW`, `DESCRIBE`, `GRANT`, `REVOKE`, `UNDROP`, `COMMENT`, `SET`, `UNSET`, `LIST`,
  `REMOVE`) and `CREATE`/`ALTER`/`DROP` of PROCEDURE / FUNCTION / TASK / STREAM / PIPE / STAGE /
  WAREHOUSE / USER / ROLE / INTEGRATION / SHARE. A user-supplied `?` placeholder is rejected up
  front (`error.snowflake.placeholders_forbidden`) — positional binds are reserved for the
  row-security splice.
- **Tables and grants** — `referencedTables` carries every table read or written (subselects
  included, CTE names excluded, `TABLE(…)`/`LATERAL`/`VALUES` function refs skipped), normalized
  to lowercase dot-joined form, feeding the host's schema allow-list and permission grants
  unchanged.
- **Row-level security** — predicates are ANDed into the WHERE clause (inserted before
  `GROUP BY` / `HAVING` / `QUALIFY` / `ORDER BY` / `LIMIT` / `OFFSET` / `FETCH` when absent),
  values bound as **positional `?` parameters**, never concatenated. Operators: `=, <>, <, <=, >,
  >=, IN, NOT IN, IS NULL`. Only provably filterable shapes are rewritten — a simple single-table
  SELECT / UPDATE / DELETE; a CTE, any subquery, any JOIN or comma-join, a set operation
  (`UNION`/`INTERSECT`/`EXCEPT`/`MINUS`), a MERGE, a `PIVOT` / `UNPIVOT` (the WHERE would filter
  columns the statement names itself), or a multi-table statement over a policied
  table **fails closed** with HTTP 422 (plain `QUALIFY` is fine; one with a subquery is caught by
  the subquery check). An empty value list is a **fail-closed deny-all** — the executor returns an
  empty result (0 affected rows for writes) without touching Snowflake. INSERT into a policied
  table is rejected outright; DDL is unaffected.
- **Masking** — post-fetch via the shared `core.api.ColumnMasker`; a directive's `columnRef`
  matches when its last dot-segment equals the result column label case-insensitively (Snowflake
  folds unquoted identifiers to uppercase), restricted columns without a directive mask FULL, and
  NULL cells pass through. `SnowflakeMaskScan` follows a masked column through the statement; a
  string in `IDENTIFIER('…')` is read part by part, whether it is written `'…'` or `$$…$$`, and
  one that is not a plain dotted name counts as any column of the row.
- **Masking a field inside a column** (`1.0.16`) — a reference may go on into a `VARIANT`,
  `OBJECT` or `ARRAY` column: `users.profile.ssn` masks the `ssn` field of the document in
  `profile` and leaves the rest of it. The driver returns such a value as JSON text;
  `SnowflakeJsonPathMasker` follows the path through it (key names without case, an array
  standing for its elements) and writes the document back, compact. Text that opens a document
  but is not strict JSON becomes `***`. Nothing in a reference says whether `profile` is a table
  or a column, so both readings are masked, and a column reached only through a path is reported
  as masked when a value was changed. In the statement the column keeps the mask under an alias;
  `profile:ssn`, `profile['…']`, `GET(profile, …)`, `TO_JSON(profile)`, `FLATTEN` over it and
  anything else computed from it is `***`, while a sibling read by a plain path (`profile:name`)
  is left alone. **Write the table in the reference**: a whole row (`OBJECT_CONSTRUCT(*)`), a
  column read by position (`$3`) and one renamed by a column list are masked only for a table
  the reference names. Only JSON is followed; a `VARIANT` that prints as markup is `***`.
- **Table aliases** (`1.0.16`) — an alias spelled like a word of the `FROM` clause (`seed`,
  `version`, `percent`, `block`, …) is the row it names, so `OBJECT_CONSTRUCT(seed.*)` over a
  masked table is `***`; earlier versions returned that row unmasked.
- **Execution** — one `PreparedStatement` per request with the host-computed statement timeout
  (`setQueryTimeout`, min 1 s); reads cap the driver at `maxRows + 1` for truncation detection.
  Driver `SQLTimeoutException`s, vendor code 604 (statement canceled), and SQLSTATE `57014` map to
  the timeout exception; other failures carry the driver message, SQLSTATE, and vendor code
  verbatim. Table samples (AF-443) run `SELECT * FROM "schema"."table"` through the same governed
  pipeline.
- **Dry-run (AF-445 / AF-634)** — `dryRun` plans the governed statement (row security spliced,
  positional binds) via an engine-synthesized `EXPLAIN USING TABULAR` prefix — Snowflake compiles
  the statement but never executes it — over the same per-request connection path.
  `SnowflakeExplainPlanMapper` reads the tabular output defensively by column label (output drift
  across releases degrades to a sparser plan, never an error): the aggregate `GlobalStats` row's
  post-pruning `bytesAssigned` becomes `QueryDryRunResult.estimatedBytesScanned` (the scan-size
  cost signal), and the operator rows (partitions assigned/total, bytes, expressions) become the
  plan tree. DDL degrades to *unsupported*; a deny-all row-security result short-circuits to a
  0-row/0-byte estimate with zero Snowflake calls.
- **Connection test & introspection** — `SELECT 1` probe; `DatabaseMetaData`-driven introspection
  (tables + views of every schema in the database except `INFORMATION_SCHEMA`, columns with
  type/nullability, `getPrimaryKeys` flags).

## i18n keys

`error.snowflake.blank`, `error.snowflake.multiple_statements`,
`error.snowflake.unsupported_statement` (`{0}` = verb), `error.snowflake.unbalanced`,
`error.snowflake.table_required`, `error.snowflake.placeholders_forbidden`,
`error.snowflake.invalid_private_key`, `error.snowflake.private_key_passphrase_required`,
`error.snowflake.private_key_passphrase_invalid`,
`error.snowflake.invalid_url_override` (`{0}` = the rejected URL),
`error.row_security_snowflake_unrewritable` (`{0}` = table),
`error.row_security_snowflake_insert_unsupported` (`{0}` = table) — all defined in the host's
`messages.properties` (+ every locale file, `MessagesParityTest`).
