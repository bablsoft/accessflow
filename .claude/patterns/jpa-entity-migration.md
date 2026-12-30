# JPA entity + Flyway migration

**When to use:** Any schema change, or any new persisted type.
**Canonical example:** `backend/src/main/java/com/bablsoft/accessflow/discovery/internal/persistence/entity/DiscoveryFindingEntity.java:25`
**Migrations:** `backend/src/main/resources/db/migration/V129__create_discovery.sql:1` (new tables + enums), `V126__add_databricks_db_type.sql` + its `.sql.conf` sidecar (enum value add)
**Tests:** `backend/src/test/java/com/bablsoft/accessflow/core/internal/persistence/entity/RowSecurityPolicyEntityTest.java`
**Related:** [modulith-module.md](modulith-module.md), [backend-test-parity.md](backend-test-parity.md), `docs/03-data-model.md`

## Shape

```java
// discovery/internal/persistence/entity/DiscoveryFindingEntity.java:25
@Entity
@Table(name = "discovery_finding")
@Access(AccessType.FIELD)
public class DiscoveryFindingEntity {

    @Id
    private UUID id;

    @Column(name = "table_name", nullable = false, columnDefinition = "text")
    private String tableName;

    // A PostgreSQL enum column needs all three annotations. columnDefinition must match
    // the SQL type name EXACTLY — snake_case, no _enum suffix.
    @Enumerated(EnumType.STRING)
    @JdbcType(PostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "data_classification")
    private DataClassification classification;

    @Version
    private Instant updatedAt;      // optimistic locking on concurrently-mutable rows
}
```

Migration filenames are `V{n}__{snake_case}.sql`, double underscore, and open with a comment
naming the issue and the intent:

```sql
-- AF-623: automated sensitive-data discovery & classification scanning. A scheduled scanner
-- samples column data through the existing per-engine sampling path, ...

CREATE TYPE discovery_finding_status AS ENUM ('PENDING', 'CONFIRMED', 'DISMISSED');

CREATE TABLE discovery_finding (
    id              UUID PRIMARY KEY,
    table_name      TEXT NOT NULL,
    status          discovery_finding_status NOT NULL DEFAULT 'PENDING',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

**Adding a value to an existing enum needs a sidecar file.** Postgres cannot add an enum value
inside a transaction, and Flyway wraps migrations in one by default:

```sql
-- V126__add_databricks_db_type.sql
ALTER TYPE db_type ADD VALUE IF NOT EXISTS 'DATABRICKS';
```
```properties
# V126__add_databricks_db_type.sql.conf   <- same basename + .conf, REQUIRED
executeInTransaction=false
```

### Changing a table that already has rows

Migrations run at application start, while the previous version's pods are still serving. On a
table that grows with usage — `audit_log`, `query_requests`, `api_requests`,
`deployment_requests`, `review_decisions`, `user_notifications`, `query_snapshots`,
`ai_analyses` — a statement that is instant on a test database can hold a lock for as long as it
takes to read every row.

| Statement | What it does on a populated table | Use instead |
|---|---|---|
| `CREATE INDEX` | blocks every insert, update and delete on the table until the build ends | accept it and say so in the header comment, or build it `CONCURRENTLY` (below) |
| `ADD CONSTRAINT … FOREIGN KEY` / `CHECK` | validates every existing row while holding its lock | `ADD CONSTRAINT … NOT VALID`, then `VALIDATE CONSTRAINT` in the next statement — validation does not block writes |
| `ADD COLUMN … DEFAULT <volatile>` (`gen_random_uuid()`, `clock_timestamp()`) | rewrites the whole table | add the column nullable, backfill, then set the default; a constant or `now()` default is not a rewrite |
| `UPDATE` of every row beside DDL | one long transaction holding the DDL's lock until the last row is written | a migration of its own, after the DDL |

A plain `CREATE INDEX` is how every index on an existing table has been added so far (53 of them,
`query_requests` and `api_requests` the most frequent targets), and it is a reasonable choice for
a table that stays small. Decide it; do not default into it.

**`CREATE INDEX CONCURRENTLY` has two prerequisites, and the second is not met in this repo yet:**

1. The `.sql.conf` sidecar with `executeInTransaction=false` — Postgres refuses `CONCURRENTLY`
   inside a transaction block. Give the index a file of its own: without a transaction, a
   failure leaves every earlier statement in the file applied.
2. `spring.flyway.postgresql.transactional-lock: false` in `application.yml`. Flyway takes a
   transactional advisory lock by default, a concurrent build waits for other transactions, and
   Flyway's documentation says the setting "should be set to `false`" for
   `CREATE INDEX CONCURRENTLY`. No migration here uses `CONCURRENTLY` and the setting is unset —
   the combination has never run in this codebase — so the first one must add the setting in the
   same change and prove under Testcontainers that the migration completes rather than hangs.

A concurrent build that fails leaves an *invalid* index behind: ignored by queries, still paid
for on every write. So the file is two statements — `DROP INDEX CONCURRENTLY IF EXISTS <name>;`
then `CREATE INDEX CONCURRENTLY <name> …;` — never a lone `CREATE … IF NOT EXISTS`, which on a
retry sees the invalid index and skips the rebuild.

A foreign-key column gets an index when the table is filtered or joined on it, or when the parent
row can be deleted — Postgres does not create one, and `ON DELETE CASCADE` then scans the child
table once per deleted parent.

## Required (acceptance checklist)

- [ ] Class name ends in `Entity`, lives in `<module>/internal/persistence/entity/`, `UUID` PK,
      `@Access(AccessType.FIELD)`, explicit `@Table(name=…)` and `@Column(nullable=…)`.
- [ ] Repository is a Spring Data interface in `<module>/internal/persistence/repo/`.
- [ ] Every PG enum column carries `@Enumerated(EnumType.STRING)` +
      `@JdbcType(PostgreSQLEnumJdbcType.class)` + a `columnDefinition` matching the SQL type name
      exactly (`snake_case`, **no** `_enum` suffix).
- [ ] `@JsonIgnore` on every encrypted/sensitive field, at the **entity**, not just the response model.
- [ ] `FetchType.LAZY` everywhere; fetch eagerly per-query via `@EntityGraph` or a join fetch.
- [ ] `@Version` on anything that can be concurrently modified.
- [ ] New migration number is `max + 1`. Find it with:
      `ls backend/src/main/resources/db/migration | sed -n 's/^V\([0-9]*\)__.*/\1/p' | sort -rn | head -1`
- [ ] Every added column is **nullable or has a DEFAULT** (zero-downtime deploys).
- [ ] `ALTER TYPE … ADD VALUE` has its `.sql.conf` sidecar with `executeInTransaction=false`.
- [ ] A new index, constraint or full-table `UPDATE` on a table that grows with usage: the lock it
      takes was considered, and the choice is stated in the migration's header comment (see
      "Changing a table that already has rows").
- [ ] `CREATE INDEX CONCURRENTLY` has a file of its own (with its `DROP INDEX CONCURRENTLY
      IF EXISTS`), has its sidecar, and `spring.flyway.postgresql.transactional-lock` is `false`.
- [ ] A new foreign-key column that is filtered, joined or cascaded on has an index.
- [ ] `docs/03-data-model.md` updated in the same commit.

## Anti-patterns

- **Editing a migration that already exists on `main`** → Flyway stores a checksum per applied
  migration. Changing the file makes *every existing deployment* fail at startup, with no
  rollback. Always write a new forward migration. `.claude/hooks/flyway-guard.sh` hard-blocks this.
- **`ALTER TYPE … ADD VALUE` without the `.sql.conf`** → passes on an empty test DB, fails on a
  real Postgres with "ALTER TYPE ... ADD cannot run inside a transaction block".
- **`columnDefinition = "discovery_finding_status_enum"`** → the SQL type has no `_enum` suffix;
  Hibernate's validation fails at boot with a type mismatch.
- **`@Enumerated` without `@JdbcType(PostgreSQLEnumJdbcType.class)`** → Hibernate binds the enum as
  `varchar` and Postgres rejects the implicit cast to the enum type.
- **`ADD COLUMN … NOT NULL` with no DEFAULT** → the migration fails on any non-empty table, and
  breaks rolling deploys where old pods still insert without the column.
- **`CREATE INDEX CONCURRENTLY` with only the sidecar** → Flyway's default transactional lock is
  still on, which Flyway documents as unsupported for this statement; the reported symptom is a
  migrate that never returns, so the application does not finish starting. Untested here — prove
  it either way before relying on it.
- **A blocking `CREATE INDEX` on `audit_log` or `query_requests`, undiscussed** → instant in CI,
  and on a large installation every query submission and audit write stalls for the length of the
  build during the upgrade.
- **`spring.jpa.hibernate.ddl-auto` anything but `validate`** → outside Testcontainers this
  silently diverges the schema from the migration history.
- **Two branches both claiming `V130`** → Flyway refuses to start on duplicate versions. Re-check
  the max at rebase time, not just at branch time.
- **A migration that only works in number order** → a number is claimed when the pull request
  opens, so `V229` can reach `main` after `V234`. Flyway runs with `out-of-order: true` and applies
  it late on a database that is already past it (`FlywayLateMigrationIntegrationTest`), in the order
  the migrations arrived, not the order of their numbers. A migration may not assume that a
  lower-numbered one from another open pull request has run, or that a higher-numbered one has not.

## Extending

Adding a `DbType` value is the widest case: the enum, a migration + sidecar, a
`validateDriverChoice` branch if the connection model isn't host/port/db/user/pass, i18n keys in
all eight message files, and the frontend union + labels. See [engine-plugin.md](engine-plugin.md)
for the full sequence.

For a *new* PG enum type, create it with `CREATE TYPE … AS ENUM` in the same migration as the
table that uses it — that keeps the type and its first consumer atomic, and there's no sidecar
needed because `CREATE TYPE` is transactional.
