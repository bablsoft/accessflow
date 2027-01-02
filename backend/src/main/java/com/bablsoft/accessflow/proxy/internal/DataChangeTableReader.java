package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The reads a data change capture adds to a customer transaction, per engine (#1656). */
final class DataChangeTableReader {

    private static final int POSTGRES_FETCH_SIZE = 1_000;
    /** MySQL Connector/J keeps every row in memory for any other value. */
    private static final int MYSQL_STREAMING = Integer.MIN_VALUE;
    /**
     * How many rows MariaDB Connector/J holds at a time. They arrive without being asked for, so a
     * small number costs no round trip.
     */
    private static final int MARIADB_FETCH_SIZE = 1;

    /** Not one added with ONLY that its partitions do not have yet: it is not valid. */
    private static final String POSTGRES_PRIMARY_KEY = """
            SELECT a.attname
            FROM pg_index i
            CROSS JOIN LATERAL unnest(i.indkey) WITH ORDINALITY AS k(attnum, position)
            JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = k.attnum
            WHERE i.indisprimary AND i.indisvalid AND i.indrelid = to_regclass(CAST(? AS text))
            ORDER BY k.position
            """;
    /** The primary key of a partitioned table covers its partitions. */
    private static final String POSTGRES_CHILD_TABLES = """
            SELECT 1 FROM pg_inherits h
            JOIN pg_class c ON c.oid = h.inhparent
            WHERE c.oid = to_regclass(CAST(? AS text)) AND c.relkind <> 'p'
            LIMIT 1
            """;
    /**
     * The key columns of a table and of its partitions and child tables, each of which can have
     * indexes of its own. They are what makes PostgreSQL take its strongest row lock for an UPDATE:
     * the columns of every unique index a foreign key can reference, and the partition key, whose
     * change deletes the row here and inserts it elsewhere. A table without any is a row without a
     * column.
     */
    private static final String POSTGRES_KEY_COLUMNS = """
            WITH RECURSIVE tree(relid) AS (
                SELECT CAST(to_regclass(CAST(? AS text)) AS oid)
                UNION
                SELECT h.inhrelid FROM pg_inherits h JOIN tree t ON h.inhparent = t.relid
            )
            SELECT a.attname, a.attgenerated <> '' AS is_generated,
                   c.relkind IN ('r', 'p') AND p.partexprs IS NULL AS is_known
            FROM tree t
            JOIN pg_class c ON c.oid = t.relid
            LEFT JOIN pg_partitioned_table p ON p.partrelid = c.oid
            LEFT JOIN LATERAL (
                SELECT u.attnum
                FROM pg_index i
                CROSS JOIN LATERAL unnest(i.indkey) WITH ORDINALITY AS u(attnum, position)
                WHERE i.indrelid = c.oid AND i.indisunique AND i.indpred IS NULL
                  AND i.indexprs IS NULL AND u.position <= i.indnkeyatts
                UNION
                SELECT unnest(p.partattrs)
            ) k ON TRUE
            LEFT JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = k.attnum
            """;
    /** The first version whose catalog has every column {@link #POSTGRES_KEY_COLUMNS} reads. */
    private static final int POSTGRES_KEY_COLUMNS_SINCE = 12;
    /** A stable function of the customer's own may read a table; the built-in ones do not. */
    private static final String POSTGRES_VARYING = """
            SELECT 1 FROM pg_proc
            WHERE (provolatile = 'v'
                   OR (provolatile = 's' AND pronamespace <> 'pg_catalog'::regnamespace))
              AND lower(proname) IN (%s)
            LIMIT 1
            """;
    /**
     * Only a volatile function may have a side effect, and a function of the customer's own may be
     * declared anything. The built-in ones named here are volatile for their result alone.
     */
    private static final String POSTGRES_SIDE_EFFECT = """
            SELECT 1 FROM pg_proc
            WHERE (pronamespace <> 'pg_catalog'::regnamespace
                   OR (provolatile = 'v' AND proname NOT IN ('random', 'random_normal',
                       'gen_random_uuid', 'uuidv4', 'uuidv7', 'clock_timestamp', 'timeofday')))
              AND lower(proname) IN (%s)
            LIMIT 1
            """;
    /** Any function of the customer's own: that it is deterministic does not say it reads no table. */
    private static final String MYSQL_VARYING = """
            SELECT 1 FROM information_schema.routines
            WHERE routine_type = 'FUNCTION' AND LOWER(routine_name) IN (%s)
            LIMIT 1
            """;
    /** A view has no engine, and MariaDB does not say which tables are behind it. */
    private static final String MYSQL_TABLE_TRANSACTIONS = """
            SELECT e.transactions FROM information_schema.tables t
            LEFT JOIN information_schema.engines e ON e.engine = t.engine
            WHERE t.table_schema = ? AND t.table_name = ?
            """;
    private static final String MARIADB_SNAPSHOT_ISOLATION =
            "SHOW SESSION VARIABLES WHERE variable_name = 'innodb_snapshot_isolation' AND value = 'ON'";
    /**
     * The columns whose value, or what a WHERE sees of it, can change while rows of the table are
     * deleted: a cascade can come back to a foreign key, a generated column can depend on one, and a
     * trigger can set the time zone that a TIMESTAMP is shown in, or the clock that gives a TIME its
     * date.
     */
    private static final String MARIADB_MOVING_COLUMNS = """
            SELECT column_name FROM information_schema.columns
            WHERE table_schema = ? AND table_name = ?
              AND (data_type IN ('timestamp', 'time') OR is_generated = 'ALWAYS')
            UNION ALL
            SELECT column_name FROM information_schema.key_column_usage
            WHERE table_schema = ? AND table_name = ? AND constraint_name IN (
                SELECT constraint_name FROM information_schema.referential_constraints
                WHERE constraint_schema = ? AND table_name = ?
                  AND (delete_rule = 'SET NULL' OR update_rule IN ('CASCADE', 'SET NULL')))
            """;
    /** Stable within a statement, which the read and the change are two of. */
    private static final Set<String> POSTGRES_PER_STATEMENT = Set.of("statement_timestamp");
    /** Built in, so the routines catalog does not list them. The clock is fixed per statement. */
    private static final Set<String> MYSQL_BUILT_IN_VARYING = Set.of("now", "current_timestamp",
            "localtime", "localtimestamp", "current_date", "curdate", "current_time", "curtime",
            "utc_date", "utc_time", "utc_timestamp", "unix_timestamp", "rand", "random_bytes",
            "uuid", "uuid_short", "uuid_v4", "uuid_v7", "sys_guid", "sysdate", "sleep", "benchmark",
            "last_insert_id", "row_count", "found_rows", "nextval", "setval", "lastval", "get_lock",
            "release_lock", "release_all_locks", "is_free_lock", "is_used_lock");

    private final DbType dbType;
    private final int timeoutSeconds;

    DataChangeTableReader(DbType dbType, int timeoutSeconds) {
        this.dbType = dbType;
        this.timeoutSeconds = timeoutSeconds;
    }

    PreparedStatement prepare(Connection connection, String sql, List<Object> binds)
            throws SQLException {
        var statement = connection.prepareStatement(sql);
        try {
            statement.setQueryTimeout(timeoutSeconds);
            for (int i = 0; i < binds.size(); i++) {
                statement.setObject(i + 1, binds.get(i));
            }
            return statement;
        } catch (SQLException | RuntimeException ex) {
            statement.close();
            throw ex;
        }
    }

    /**
     * Answers with the columns of the table and no row. It locks like the read that follows, which
     * keeps the table's definition as it is from here to the end of the transaction.
     */
    PreparedStatement prepareDescribe(Connection connection, DataChangePlan.Recordable plan)
            throws SQLException {
        return prepare(connection, "SELECT * FROM " + plan.tableName() + " WHERE FALSE FOR UPDATE",
                List.of());
    }

    /**
     * A SELECT whose values {@link #readRow} reads, without the driver holding all of them in
     * memory. Until its result is closed the connection must run nothing else. By the driver and not
     * the engine, as an uploaded one may be either: MariaDB's refuses the value MySQL's needs.
     */
    PreparedStatement prepareRead(Connection connection, String sql, List<Object> binds)
            throws SQLException {
        boolean postgres = dbType == DbType.POSTGRESQL;
        var select = prepare(connection, postgres ? sql : withServerTimeout(sql), binds);
        try {
            if (postgres) {
                select.setFetchSize(POSTGRES_FETCH_SIZE);
                keepTextResults(select);
            } else {
                select.setQueryTimeout(0);
                boolean mysqlDriver = connection.getMetaData().getDriverName().startsWith("MySQL");
                select.setFetchSize(mysqlDriver ? MYSQL_STREAMING : MARIADB_FETCH_SIZE);
            }
            return select;
        } catch (SQLException | RuntimeException ex) {
            select.close();
            throw ex;
        }
    }

    /**
     * The time limit, kept by the server alone: MariaDB runs what is in the first comment, MySQL
     * follows the hint. A limit the driver keeps ends with the first row, and a later one can be
     * locked by someone else. If it ends the read before that, MySQL's driver loses the open result
     * and the connection cannot even roll back.
     */
    private String withServerTimeout(String select) {
        return "/*M!100100 SET STATEMENT max_statement_time=" + timeoutSeconds + " FOR */ "
                + "SELECT /*+ MAX_EXECUTION_TIME(" + timeoutSeconds * 1_000L + ") */"
                + select.substring("SELECT".length());
    }

    /**
     * The lock the read of the rows takes: the one the statement itself would. On PostgreSQL an
     * UPDATE that leaves the keys alone takes a weaker one, which does not block an insert into a
     * table that references the row. Both keep everyone else from changing it, so where it is
     * unclear the stronger one only makes others wait.
     */
    String lockClause(Connection connection, DataChangePlan.Recordable plan) throws SQLException {
        return dbType == DbType.POSTGRESQL && plan.assignsWholeColumns()
                && connection.getMetaData().getDatabaseMajorVersion() >= POSTGRES_KEY_COLUMNS_SINCE
                && leavesKeysAlone(connection, plan) ? " FOR NO KEY UPDATE" : " FOR UPDATE";
    }

    /**
     * Not known, so {@code false}, for a view, which does not show the keys of its table, for a table
     * partitioned by an expression, and for a generated key column, which can change without being
     * assigned.
     */
    private boolean leavesKeysAlone(Connection connection, DataChangePlan.Recordable plan)
            throws SQLException {
        try (PreparedStatement select = prepare(connection, POSTGRES_KEY_COLUMNS,
                List.of(plan.tableName()));
             ResultSet rs = select.executeQuery()) {
            boolean found = false;
            while (rs.next()) {
                if (!rs.getBoolean("is_known") || rs.getBoolean("is_generated")
                        || plan.assigns(rs.getString("attname"))) {
                    return false;
                }
                found = true;
            }
            return found;
        }
    }

    /**
     * Whether the rows of a DELETE are looked for afterwards, to see that they are gone. Equal counts
     * alone do not say so. The plain read takes the transaction's snapshot, and MariaDB can be set to
     * refuse every later statement a row that someone else has changed since. There it is left out
     * where the count does prove the rows: each of them is locked and still meets the WHERE when its
     * turn comes, so each is deleted, and with an equal count nothing else is.
     */
    boolean looksForDeletedRows(Connection connection, DataChangePlan.Recordable plan,
                                ResultSetMetaData meta) throws SQLException {
        return dbType == DbType.POSTGRESQL || plan.plainlyReads().isEmpty()
                || !refusesRowsNewerThanTheSnapshot(connection)
                || !steadyColumns(connection, plan, meta).containsAll(plan.plainlyReads().get());
    }

    private boolean refusesRowsNewerThanTheSnapshot(Connection connection) throws SQLException {
        try (PreparedStatement select = prepare(connection, MARIADB_SNAPSHOT_ISOLATION, List.of());
             ResultSet rs = select.executeQuery()) {
            return rs.next();
        }
    }

    /** The columns that keep their value; one that the table does not show is not among them. */
    private Set<String> steadyColumns(Connection connection, DataChangePlan.Recordable plan,
                                      ResultSetMetaData meta) throws SQLException {
        var steady = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            steady.add(meta.getColumnName(i));
        }
        List<Object> table = List.of(meta.getCatalogName(1), mysqlName(plan));
        try (PreparedStatement select = prepare(connection, MARIADB_MOVING_COLUMNS,
                Collections.nCopies(3, table).stream().flatMap(List::stream).toList());
             ResultSet rs = select.executeQuery()) {
            while (rs.next()) {
                steady.remove(rs.getString(1));
            }
        }
        return steady;
    }

    /**
     * The rows with one of {@code keys}, as the statement left them. Under REPEATABLE READ a plain
     * read on MySQL and MariaDB shows the transaction's snapshot, which an earlier read or a catalog
     * lookup may have taken before someone else's last change. A locking one does not. It has to go
     * through the key, or the server may look at, and lock, every row of the table. A plain read does
     * see that this transaction deleted a row, and a lock there would only hold what is next to it.
     */
    PreparedStatement prepareReadBack(Connection connection, DataChangePlan.Recordable plan,
                                      List<String> primaryKey, String exactKey,
                                      List<List<Object>> keys) throws SQLException {
        var binds = keys.stream().flatMap(List::stream).toList();
        boolean locking = dbType != DbType.POSTGRESQL
                && plan.operation() == DataChangeOperation.UPDATE;
        var select = prepareRead(connection, "SELECT *" + exactKey + " FROM " + plan.tableName()
                + (locking ? " FORCE INDEX (PRIMARY)" : "") + " WHERE "
                + anyOfKeys(primaryKey, keys.size())
                + (locking ? " FOR UPDATE" : ""), binds);
        bindKeyText(select, binds);
        return select;
    }

    private String anyOfKeys(List<String> primaryKey, int keys) {
        var predicate = "(" + String.join(" AND ", primaryKey.stream()
                .map(column -> IdentifierQuoter.quote(dbType, column) + " = ?").toList()) + ")";
        return String.join(" OR ", Collections.nCopies(keys, predicate));
    }

    /** Whether one of {@code keys} stands for more than one row of a table with child tables. */
    boolean anySharedKey(Connection connection, DataChangePlan.Recordable plan,
                         List<String> primaryKey, List<List<Object>> keys) throws SQLException {
        var binds = keys.stream().flatMap(List::stream).toList();
        var columns = primaryKey.stream().map(column -> IdentifierQuoter.quote(dbType, column)).toList();
        try (PreparedStatement select = prepare(connection, "SELECT 1 FROM " + plan.tableName()
                + " WHERE " + anyOfKeys(primaryKey, keys.size()) + " GROUP BY "
                + String.join(", ", columns) + " HAVING COUNT(*) > 1 LIMIT 1", binds)) {
            bindKeyText(select, binds);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** The planned statement on exactly the rows with one of {@code keys}. */
    PreparedStatement prepareOnKeys(Connection connection, DataChangePlan.Recordable plan,
                                    List<String> primaryKey, List<List<Object>> keys)
            throws SQLException {
        var columns = primaryKey.stream()
                .map(column -> IdentifierQuoter.quote(dbType, column)).toList();
        var binds = keys.stream().flatMap(List::stream).toList();
        var statement = prepare(connection, plan.onKeys(columns, keys.size()), binds);
        bindKeyText(statement, binds);
        return statement;
    }

    /** Sent untyped, as a literal would be: an enum column does not compare to varchar. */
    private void bindKeyText(PreparedStatement statement, List<Object> binds) throws SQLException {
        if (dbType != DbType.POSTGRESQL) {
            return;
        }
        for (int i = 0; i < binds.size(); i++) {
            if (binds.get(i) instanceof String text) {
                statement.setObject(i + 1, text, Types.OTHER);
            }
        }
    }

    /**
     * pgjdbc switches a statement it has seen a few times to binary results, whose text form can
     * differ ({@code 30} becomes {@code 30.0}). The two reads are different statements, so one
     * could be switched and the other not, and an untouched column would look changed. A threshold
     * of 0 never switches. The driver has its own class loader, hence the lookup by name.
     */
    private static void keepTextResults(PreparedStatement statement) throws SQLException {
        var driverStatement = statement.unwrap(PreparedStatement.class);
        try {
            Class.forName("org.postgresql.PGStatement", false,
                            driverStatement.getClass().getClassLoader())
                    .getMethod("setPrepareThreshold", int.class).invoke(driverStatement, 0);
        } catch (ReflectiveOperationException ex) {
            throw new SQLException("Cannot turn off binary results", ex);
        }
    }

    /**
     * Whether the result of any of these functions can change between two statements of one
     * transaction.
     */
    boolean anyVarying(Connection connection, Set<String> functions) throws SQLException {
        if (functions.isEmpty()) {
            return false;
        }
        boolean postgres = dbType == DbType.POSTGRESQL;
        if (functions.stream().anyMatch(SqlTextFunctions::reads) || !Collections.disjoint(functions,
                postgres ? POSTGRES_PER_STATEMENT : MYSQL_BUILT_IN_VARYING)) {
            return true;
        }
        return anyListed(connection, postgres ? POSTGRES_VARYING : MYSQL_VARYING, functions);
    }

    /**
     * Whether any of these functions may change something a WHERE can read for the next row of the
     * same statement: a setting, a session variable, a sequence.
     */
    boolean anySideEffect(Connection connection, Set<String> functions) throws SQLException {
        if (functions.isEmpty()) {
            return false;
        }
        if (functions.stream().anyMatch(SqlTextFunctions::reads)) {
            return true;
        }
        return anyListed(connection,
                dbType == DbType.POSTGRESQL ? POSTGRES_SIDE_EFFECT : MYSQL_VARYING, functions);
    }

    private boolean anyListed(Connection connection, String lookup, Set<String> functions)
            throws SQLException {
        var sql = lookup.formatted(String.join(", ", Collections.nCopies(functions.size(), "?")));
        try (PreparedStatement select = prepare(connection, sql, List.copyOf(functions));
             ResultSet rs = select.executeQuery()) {
            return rs.next();
        }
    }

    /**
     * Why a change of the table cannot be recorded, if it cannot. Whether a rollback undoes one is
     * up to its storage engine on MySQL and MariaDB: MyISAM, Aria and MEMORY keep it.
     */
    Optional<DataChangeUnrecordedReason> unrecordableTable(Connection connection,
                                                           DataChangePlan.Recordable plan,
                                                           ResultSetMetaData meta) throws SQLException {
        if (dbType == DbType.POSTGRESQL) {
            return Optional.empty();
        }
        try (PreparedStatement select = prepare(connection, MYSQL_TABLE_TRANSACTIONS,
                List.of(meta.getCatalogName(1), mysqlName(plan)));
             ResultSet rs = select.executeQuery()) {
            var transactions = rs.next() ? rs.getString(1) : null;
            if (transactions == null) {
                return Optional.of(DataChangeUnrecordedReason.UNSUPPORTED_STATEMENT);
            }
            return "YES".equalsIgnoreCase(transactions) ? Optional.empty()
                    : Optional.of(DataChangeUnrecordedReason.NO_TRANSACTIONS);
        }
    }

    private static String mysqlName(DataChangePlan.Recordable plan) {
        return plan.table().getName().replace("`", "");
    }

    /** The primary-key columns as the server reports them, in key order. */
    List<String> primaryKey(Connection connection, DataChangePlan.Recordable plan,
                            ResultSetMetaData meta) throws SQLException {
        return dbType == DbType.POSTGRESQL ? postgresPrimaryKey(connection, plan)
                : catalogPrimaryKey(connection, plan, meta);
    }

    /** The server resolves the name as written, search path and quoting included. */
    private List<String> postgresPrimaryKey(Connection connection, DataChangePlan.Recordable plan)
            throws SQLException {
        var names = new ArrayList<String>();
        try (PreparedStatement select = prepare(connection, POSTGRES_PRIMARY_KEY,
                List.of(plan.tableName()));
             ResultSet rs = select.executeQuery()) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    /**
     * Whether other tables inherit from it. A statement on the table changes their rows as well, and
     * its primary key does not cover them: one key can stand for several rows.
     */
    boolean hasChildTables(Connection connection, DataChangePlan.Recordable plan)
            throws SQLException {
        if (dbType != DbType.POSTGRESQL) {
            return false;
        }
        try (PreparedStatement select = prepare(connection, POSTGRES_CHILD_TABLES,
                List.of(plan.tableName()));
             ResultSet rs = select.executeQuery()) {
            return rs.next();
        }
    }

    /**
     * By the statement's own table name, not the result set's: for a view that is its base table,
     * whose key need not be unique in the view.
     */
    private static List<String> catalogPrimaryKey(Connection connection,
                                                  DataChangePlan.Recordable plan,
                                                  ResultSetMetaData meta) throws SQLException {
        var bySequence = new TreeMap<Short, String>();
        try (ResultSet rs = connection.getMetaData().getPrimaryKeys(meta.getCatalogName(1), null,
                mysqlName(plan))) {
            while (rs.next()) {
                bySequence.put(rs.getShort("KEY_SEQ"), rs.getString("COLUMN_NAME"));
            }
        }
        return List.copyOf(bySequence.values());
    }

    /** The first {@code columns} of the result, which are the table's own. */
    List<String> readRow(ResultSet rs, ResultSetMetaData meta, int columns) throws SQLException {
        var row = new ArrayList<String>(columns);
        for (int i = 1; i <= columns; i++) {
            row.add(readText(rs, i, meta.getColumnType(i)));
        }
        return row;
    }

    /** The database's own text form, which loses nothing; binary is Base64 as in query results. */
    private String readText(ResultSet rs, int index, int jdbcType) throws SQLException {
        return switch (jdbcType) {
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> {
                var bytes = rs.getBytes(index);
                yield bytes == null ? null : JdbcResultRowMapper.encodeBytes(bytes);
            }
            case Types.BIT, Types.BOOLEAN -> switch (rs.getObject(index)) {
                case null -> null;
                case byte[] bits -> new BigInteger(1, bits).toString();
                case Boolean flag -> dbType == DbType.POSTGRESQL ? flag.toString()
                        : storedNumber(rs, index).toString();
                case Object value -> value.toString();
            };
            default -> rs.getString(index);
        };
    }

    /**
     * What to select beside the columns of the table so that {@link #readKey} can tell every key,
     * where MySQL and MariaDB do not print it exactly. A FLOAT has six digits, which neither equal it
     * nor tell it from the next one: as a DOUBLE it is exact. A TIMESTAMP has no offset, and when the
     * clock is set back two of them look the same: for those it is whether the text means this one.
     * That only matters where rows are changed or recorded by their key, {@code exact}, and not where
     * they are only looked for.
     */
    String exactKey(ResultSetMetaData meta, List<String> primaryKey, List<Integer> indexes,
                    boolean exact) throws SQLException {
        var columns = new StringBuilder();
        for (int i = 0; i < indexes.size(); i++) {
            var name = IdentifierQuoter.quote(dbType, primaryKey.get(i));
            if (isFloat(meta, indexes.get(i) + 1)) {
                columns.append(", ").append(name).append(" + 0e0");
            } else if (isTimestamp(meta, indexes.get(i) + 1)) {
                columns.append(!exact ? ", 1" : ", UNIX_TIMESTAMP(CAST(" + name
                        + " AS DATETIME(6))) = UNIX_TIMESTAMP(" + name + ")");
            }
        }
        return columns.toString();
    }

    private boolean isFloat(ResultSetMetaData meta, int column) throws SQLException {
        return dbType != DbType.POSTGRESQL && meta.getColumnType(column) == Types.REAL;
    }

    private boolean isTimestamp(ResultSetMetaData meta, int column) throws SQLException {
        return dbType != DbType.POSTGRESQL
                && "TIMESTAMP".equalsIgnoreCase(meta.getColumnTypeName(column));
    }

    /**
     * The values at these zero-based positions, as binds that equal what is stored, or {@code null}
     * for one that no bind names. What {@link #exactKey} adds comes after the {@code columns} of the
     * table.
     */
    List<Object> readKey(ResultSet rs, ResultSetMetaData meta, List<Integer> indexes, int columns)
            throws SQLException {
        int exact = columns;
        var key = new ArrayList<Object>(indexes.size());
        for (int index : indexes) {
            if (isFloat(meta, index + 1)) {
                key.add(rs.getDouble(++exact));
            } else if (isTimestamp(meta, index + 1)) {
                key.add(rs.getBoolean(++exact) ? rs.getString(index + 1) : null);
            } else {
                key.add(keyValue(rs, meta, index + 1));
            }
        }
        return key;
    }

    /**
     * As text where a Java type would lose something: a {@code java.sql.Time} has no microseconds and
     * ends at 24 hours, and the calendar behind a {@code java.sql.Date} skips days in 1582.
     */
    private Object keyValue(ResultSet rs, ResultSetMetaData meta, int column) throws SQLException {
        int type = meta.getColumnType(column);
        if (dbType == DbType.POSTGRESQL) {
            // Those keep the name of their type, without which the server could not read their text. Of
            // an interval the driver's object keeps less than its text.
            boolean named = (type == Types.OTHER || type == Types.STRUCT)
                    && !"interval".equals(meta.getColumnTypeName(column));
            return named ? rs.getObject(column) : rs.getString(column);
        }
        if ("YEAR".equalsIgnoreCase(meta.getColumnTypeName(column))) {
            return storedNumber(rs, column);
        }
        return switch (type) {
            case Types.DATE, Types.TIME, Types.TIMESTAMP -> rs.getString(column);
            default -> switch (rs.getObject(column)) {
                case Boolean ignored -> storedNumber(rs, column);
                // As bytes it would be compared as text.
                case byte[] bits when type == Types.BIT -> new BigInteger(1, bits);
                case Object value -> value;
            };
        };
    }

    /**
     * MySQL drivers read a TINYINT(1) as a boolean and a YEAR as a date; the column holds a small
     * number either way.
     */
    private static Integer storedNumber(ResultSet rs, int index) throws SQLException {
        return rs.getInt(index);
    }
}
