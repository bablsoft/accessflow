package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.QueryExecutionRequest;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.proxy.api.DataChange;
import com.bablsoft.accessflow.proxy.api.DataChangeAfterState;
import com.bablsoft.accessflow.proxy.api.DataChangeOperation;
import com.bablsoft.accessflow.proxy.api.DataChangePolicy;
import com.bablsoft.accessflow.proxy.api.DataChangeRecorder;
import com.bablsoft.accessflow.proxy.api.DataChangeSet;
import com.bablsoft.accessflow.proxy.api.DataChangeUnrecordedReason;
import com.bablsoft.accessflow.proxy.api.UnrecordedDataChange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * Records the rows one execution changes (#1656). Everything runs on the statement's own
 * connection inside its transaction: the rows are read and locked, so nobody else can
 * change them before the commit, then the statement runs, then the same rows are read again by
 * primary key. A statement whose WHERE could pick other rows by then runs on the keys that were
 * read instead.
 *
 * <p>A statement that cannot be recorded fails the execution when the policy says so. Otherwise it
 * runs, and the record says that its values are missing and why.
 */
final class DataChangeCapture {

    private static final Logger log = LoggerFactory.getLogger(DataChangeCapture.class);
    private static final int READ_BACK_CHUNK = 200;
    /** PostgreSQL takes 65,535 bind values a statement, its older drivers half of that. */
    private static final int MAX_KEY_VALUES = 32_767;

    private final DataChangeRecorder recorder;
    private final MessageSource messageSource;
    private final QueryExecutionRequest request;
    private final DbType dbType;
    private final DataChangePolicy policy;
    private final DataChangeTableReader reader;
    private final List<DataChange> changes = new ArrayList<>();
    private final List<UnrecordedDataChange> unrecorded = new ArrayList<>();
    private int remainingRows;
    private long remainingBytes;

    DataChangeCapture(DataChangeRecorder recorder, MessageSource messageSource,
                      QueryExecutionRequest request, DbType dbType, DataChangePolicy policy,
                      int timeoutSeconds, long maxBytes) {
        this.recorder = recorder;
        this.messageSource = messageSource;
        this.request = request;
        this.dbType = dbType;
        this.policy = policy;
        this.reader = new DataChangeTableReader(dbType, timeoutSeconds);
        this.remainingRows = policy.maxRows();
        this.remainingBytes = maxBytes;
    }

    /**
     * What is known before a row is read. {@code kept} are the positions of the columns that are
     * recorded, {@code exactKey} is what both reads select beside the table's columns,
     * {@code pinned} says that the statement has to run on the keys that are read,
     * {@code sharedKeys} that other rows can have the same ones, and {@code readAgain} that the rows
     * are looked for after it.
     */
    private record Target(List<String> columns, List<ColumnMaskResolver.AppliedMask> masks,
                          List<Integer> kept, List<String> primaryKey, List<Integer> keyIndexes,
                          String exactKey, boolean pinned, boolean sharedKeys, boolean readAgain) {
    }

    /** What was read before the statement ran; {@code keys} is empty without a primary key. */
    private record Before(Target target, List<List<String>> rows, List<List<Object>> keys,
                          long bytes) {
    }

    /** The statement cannot be recorded; whether it may run anyway is up to the policy. */
    private static final class NotRecordable extends Exception {

        private final DataChangeUnrecordedReason reason;

        NotRecordable(DataChangeUnrecordedReason reason, Throwable cause) {
            super(reason.name(), cause);
            this.reason = reason;
        }

        NotRecordable(DataChangeUnrecordedReason reason) {
            this(reason, null);
        }
    }

    @FunctionalInterface
    private interface ExtraRead<T> {
        T run() throws SQLException, NotRecordable;
    }

    /** Runs one statement and returns its affected-row count. */
    long run(Connection connection, RowSecurityRewriter.RewriteResult rewrite, int statementIndex)
            throws SQLException {
        return switch (DataChangePlan.of(rewrite.sql(), request.dataChangeOrigin().kind())) {
            case DataChangePlan.Untouched ignored -> execute(connection, rewrite);
            case DataChangePlan.Unrecordable plan ->
                    runUnrecorded(connection, rewrite, statementIndex, plan);
            case DataChangePlan.Recordable plan ->
                    runRecorded(connection, rewrite, statementIndex, plan);
        };
    }

    private long execute(Connection connection, RowSecurityRewriter.RewriteResult rewrite)
            throws SQLException {
        try (PreparedStatement statement = reader.prepare(connection, rewrite.sql(),
                rewrite.binds())) {
            return runWrite(statement);
        }
    }

    private long runWrite(PreparedStatement statement) throws SQLException {
        // Rows an EXPLAIN ANALYZE answers with are a plan, not a count.
        return DefaultQueryExecutor.runWrite(statement, request.queryType() != QueryType.OTHER);
    }

    /**
     * Runs the statement on the rows that were read. When it does not change all of them it is
     * undone, so that it can still run as written where the policy lets it.
     */
    private long executePinned(Connection connection, DataChangePlan.Recordable plan, Before before)
            throws SQLException, NotRecordable {
        var savepoint = policy.rejectUnrecordable() ? null : connection.setSavepoint();
        long affected;
        try (PreparedStatement statement = reader.prepareOnKeys(connection, plan,
                before.target().primaryKey(), before.keys())) {
            affected = runWrite(statement);
        }
        if (affected != before.rows().size()) {
            if (savepoint != null) {
                connection.rollback(savepoint);
            }
            throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
        }
        if (savepoint != null) {
            connection.releaseSavepoint(savepoint);
        }
        return affected;
    }

    private long runUnrecorded(Connection connection, RowSecurityRewriter.RewriteResult rewrite,
                               int statementIndex, DataChangePlan.Unrecordable plan)
            throws SQLException {
        var cause = new NotRecordable(plan.reason());
        failWhenRequired(cause);
        long affected = execute(connection, rewrite);
        if (affected > 0 || plan.nested()) {
            addUnrecorded(statementIndex, plan.operation(), plan.tableName(), affected, cause);
        }
        return affected;
    }

    private long runRecorded(Connection connection, RowSecurityRewriter.RewriteResult rewrite,
                             int statementIndex, DataChangePlan.Recordable plan)
            throws SQLException {
        Before before;
        long affected;
        try {
            before = attempt(connection, () -> {
                var read = readRows(connection, rewrite, plan, describe(connection, plan));
                requireKeysOfTheirOwn(connection, plan, read);
                return read;
            });
            affected = before.target().pinned() ? executePinned(connection, plan, before)
                    : execute(connection, rewrite);
        } catch (NotRecordable cause) {
            failWhenRequired(cause);
            long unrecordedRows = execute(connection, rewrite);
            if (unrecordedRows > 0) {
                addUnrecorded(statementIndex, plan.operation(), plan.tableName(), unrecordedRows,
                        cause);
            }
            return unrecordedRows;
        }
        try {
            attempt(connection, () -> {
                readAfter(connection, plan, before, affected, statementIndex);
                return null;
            });
        } catch (NotRecordable cause) {
            failWhenRequired(cause);
            if (affected > 0) {
                addUnrecorded(statementIndex, plan.operation(), plan.tableName(), affected, cause);
            }
        }
        return affected;
    }

    /**
     * Runs extra reads so that the statement survives them. An error inside a PostgreSQL
     * transaction ends it, so when the statement is allowed to run unrecorded, whatever stops the
     * reads is undone up to a savepoint.
     */
    private <T> T attempt(Connection connection, ExtraRead<T> read)
            throws SQLException, NotRecordable {
        if (policy.rejectUnrecordable()) {
            return read.run();
        }
        var savepoint = connection.setSavepoint();
        try {
            var result = read.run();
            connection.releaseSavepoint(savepoint);
            return result;
        } catch (NotRecordable ex) {
            connection.rollback(savepoint);
            throw ex;
        } catch (SQLException ex) {
            try {
                connection.rollback(savepoint);
            } catch (SQLException gone) {
                // So is the transaction: a deadlock, for one, ends it. That is what went wrong.
                ex.addSuppressed(gone);
                throw ex;
            }
            throw new NotRecordable(DataChangeUnrecordedReason.READ_FAILED, ex);
        }
    }

    private void failWhenRequired(NotRecordable cause) {
        if (!policy.rejectUnrecordable()) {
            return;
        }
        var key = DataChangeRefusalMessages.key(cause.reason);
        var message = cause.reason == DataChangeUnrecordedReason.TOO_MANY_ROWS
                ? msg(key, policy.maxRows()) : msg(key);
        throw new QueryExecutionFailedException(message, null, null, 0, null);
    }

    private void addUnrecorded(int statementIndex, DataChangeOperation operation, String tableName,
                               long affected, NotRecordable cause) {
        // Not the driver's message: it can quote a value the submitter's masks hide.
        log.warn("Statement {} of {} {} on datasource {} is not recorded: {} (SQLState {})",
                statementIndex, request.dataChangeOrigin().kind(), request.dataChangeOrigin().id(),
                request.datasourceId(), cause.reason,
                cause.getCause() instanceof SQLException refused ? refused.getSQLState() : null);
        unrecorded.add(new UnrecordedDataChange(statementIndex, tableName, operation, affected,
                cause.reason));
    }

    /**
     * Commits the customer transaction with its record stored around it. When the commit itself
     * fails the record is removed only if the database answered that it rolled back; otherwise the
     * change may have been applied, and the record stays as unconfirmed.
     */
    void commit(Connection connection) throws SQLException {
        if (changes.isEmpty() && unrecorded.isEmpty()) {
            connection.commit();
            return;
        }
        var changeSetId = prepareRecord();
        try {
            connection.commit();
        } catch (SQLException ex) {
            if (rolledBack(ex)) {
                discard(changeSetId);
            }
            throw ex;
        }
        try {
            recorder.confirm(changeSetId);
        } catch (RuntimeException ex) {
            // The customer change is committed: failing now would report it as not applied.
            log.error("Change set {} was committed but could not be confirmed", changeSetId, ex);
        }
    }

    private UUID prepareRecord() {
        try {
            return recorder.prepare(new DataChangeSet(request.dataChangeOrigin(),
                    request.datasourceId(), dbType, changes, unrecorded));
        } catch (RuntimeException ex) {
            throw new QueryExecutionFailedException(msg("error.data_change.store_failed"), null,
                    null, 0, ex);
        }
    }

    private void discard(UUID changeSetId) {
        try {
            recorder.discard(changeSetId);
        } catch (RuntimeException ex) {
            log.error("Change set {} was rolled back but could not be discarded", changeSetId, ex);
        }
    }

    /** Integrity violation or transaction rollback, except 40003 (statement completion unknown). */
    private static boolean rolledBack(SQLException ex) {
        var state = ex.getSQLState();
        return state != null && !state.equals("40003")
                && (state.startsWith("23") || state.startsWith("40"));
    }

    /**
     * Everything that has to be asked before the rows are read: while a MySQL driver streams them,
     * the connection can run nothing else, and MariaDB's would load the rest into memory first.
     */
    private Target describe(Connection connection, DataChangePlan.Recordable plan)
            throws SQLException, NotRecordable {
        // The WHERE can pick other rows by the time the statement runs, or while it runs: what it
        // computes for one row can change what the WHERE reads for the next.
        boolean pinned = !plan.stableWhere() || !plan.quietValues()
                || reader.anyVarying(connection, plan.whereFunctions())
                || reader.anySideEffect(connection, plan.valueFunctions());
        try (PreparedStatement select = reader.prepareDescribe(connection, plan);
             ResultSet none = select.executeQuery()) {
            var meta = none.getMetaData();
            var unrecordable = reader.unrecordableTable(connection, plan, meta);
            if (unrecordable.isPresent()) {
                throw new NotRecordable(unrecordable.get());
            }
            var columns = columnNames(meta);
            var primaryKey = usableKey(columns, reader.primaryKey(connection, plan, meta));
            boolean sharedKeys = !primaryKey.isEmpty()
                    && (pinned || plan.operation() == DataChangeOperation.UPDATE)
                    && reader.hasChildTables(connection, plan);
            if (pinned && (primaryKey.isEmpty() || sharedKeys)) {
                throw new NotRecordable(DataChangeUnrecordedReason.UNSTABLE_ROWS);
            }
            var keyIndexes = indexesOf(columns, primaryKey);
            return new Target(columns, masks(meta), keptColumns(meta), primaryKey, keyIndexes,
                    reader.exactKey(meta, primaryKey, keyIndexes,
                            pinned || plan.operation() == DataChangeOperation.UPDATE), pinned, sharedKeys,
                    plan.operation() != DataChangeOperation.DELETE
                            || reader.looksForDeletedRows(connection, plan, meta));
        }
    }

    private Before readRows(Connection connection, RowSecurityRewriter.RewriteResult rewrite,
                            DataChangePlan.Recordable plan, Target target)
            throws SQLException, NotRecordable {
        // Not setMaxRows: where a driver applies that itself, the server still locks every row. A
        // statement with a LIMIT of its own is not recordable.
        try (PreparedStatement select = reader.prepareRead(connection, plan.read(target.exactKey())
                + " LIMIT " + (remainingRows + 1L) + reader.lockClause(connection, plan),
                rewrite.binds());
             ResultSet rs = select.executeQuery()) {
            var meta = rs.getMetaData();
            var rows = new ArrayList<List<String>>();
            var keys = new ArrayList<List<Object>>();
            long bytes = 0;
            while (rs.next()) {
                if (rows.size() >= remainingRows) {
                    throw new NotRecordable(DataChangeUnrecordedReason.TOO_MANY_ROWS);
                }
                var row = reader.readRow(rs, meta, target.columns().size());
                bytes += estimate(row);
                if (bytes > remainingBytes) {
                    throw new NotRecordable(DataChangeUnrecordedReason.TOO_LARGE);
                }
                rows.add(row);
                if (!target.primaryKey().isEmpty()) {
                    var key = reader.readKey(rs, meta, target.keyIndexes(), target.columns().size());
                    if (key.contains(null)) {
                        // It would stand for another row.
                        throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
                    }
                    keys.add(key);
                }
            }
            if (target.pinned()
                    && (long) rows.size() * target.primaryKey().size() > MAX_KEY_VALUES) {
                throw new NotRecordable(DataChangeUnrecordedReason.TOO_LARGE);
            }
            return new Before(target, rows, keys, bytes);
        }
    }

    /**
     * Looks for rows that share a key with one that was read, while each still has it: if the
     * statement moved the key, the read after it would find only the other row.
     */
    private void requireKeysOfTheirOwn(Connection connection, DataChangePlan.Recordable plan,
                                       Before before) throws SQLException, NotRecordable {
        var target = before.target();
        if (!target.sharedKeys() || afterState(plan, target) != DataChangeAfterState.RECORDED) {
            return;
        }
        for (var chunk : chunks(before.keys())) {
            if (reader.anySharedKey(connection, plan, target.primaryKey(), chunk)) {
                throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
            }
        }
    }

    private void readAfter(Connection connection, DataChangePlan.Recordable plan, Before before,
                           long affected, int statementIndex) throws SQLException, NotRecordable {
        var target = before.target();
        var state = afterState(plan, target);
        // More rows than were read: one appeared between the read and the statement. Fewer: the
        // database skipped some (a trigger), which only a read-back can show.
        if (affected > before.rows().size()
                || (affected < before.rows().size() && state != DataChangeAfterState.RECORDED)) {
            throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
        }
        if (before.rows().isEmpty()) {
            return;
        }
        var after = new HashMap<List<Object>, List<String>>();
        long bytes = before.bytes();
        if (state == DataChangeAfterState.RECORDED
                || (state == DataChangeAfterState.DELETED && target.readAgain())) {
            bytes = readBack(connection, plan, before, after);
        }
        // Equal counts do not prove equal rows: a deleted row that is still there was not deleted.
        if (state == DataChangeAfterState.DELETED && !after.isEmpty()) {
            throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
        }
        var rows = new ArrayList<DataChange.Row>(before.rows().size());
        for (int i = 0; i < before.rows().size(); i++) {
            List<String> rowAfter = null;
            if (state == DataChangeAfterState.RECORDED) {
                // Removed, as it stands for one row: a second one with its key was not found again.
                rowAfter = after.remove(comparable(before.keys().get(i)));
                if (rowAfter == null) {
                    throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
                }
            }
            rows.add(toRow(before.rows().get(i), rowAfter, target));
        }
        var columns = target.kept().stream()
                .map(i -> new DataChange.Column(target.columns().get(i), target.masks().get(i) != null))
                .toList();
        var recordedKey = target.keyIndexes().stream().filter(target.kept()::contains)
                .map(target.columns()::get).toList();
        changes.add(new DataChange(statementIndex, plan.tableName(), plan.operation(),
                recordedKey, state, columns, rows));
        remainingRows -= rows.size();
        remainingBytes -= bytes;
    }

    private static DataChangeAfterState afterState(DataChangePlan.Recordable plan, Target target) {
        if (plan.operation() == DataChangeOperation.DELETE) {
            return DataChangeAfterState.DELETED;
        }
        if (target.primaryKey().isEmpty()) {
            return DataChangeAfterState.NO_PRIMARY_KEY;
        }
        boolean keyChanged = target.primaryKey().stream().anyMatch(plan::assigns);
        return keyChanged ? DataChangeAfterState.PRIMARY_KEY_CHANGED : DataChangeAfterState.RECORDED;
    }

    /**
     * Reads the captured rows again into {@code after}, by primary key, and returns the bytes of
     * both reads. Two rows with one key cannot be told apart.
     */
    private long readBack(Connection connection, DataChangePlan.Recordable plan, Before before,
                          Map<List<Object>, List<String>> after) throws SQLException, NotRecordable {
        var target = before.target();
        long bytes = before.bytes();
        for (var chunk : chunks(before.keys())) {
            try (PreparedStatement select = reader.prepareReadBack(connection, plan,
                    target.primaryKey(), target.exactKey(), chunk);
                 ResultSet rs = select.executeQuery()) {
                var meta = rs.getMetaData();
                while (rs.next()) {
                    var row = reader.readRow(rs, meta, target.columns().size());
                    bytes += estimate(row);
                    if (bytes > remainingBytes) {
                        throw new NotRecordable(DataChangeUnrecordedReason.TOO_LARGE);
                    }
                    var key = comparable(reader.readKey(rs, meta, target.keyIndexes(),
                            target.columns().size()));
                    if (after.put(key, row) != null) {
                        throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
                    }
                }
            }
        }
        return bytes;
    }

    private static List<List<List<Object>>> chunks(List<List<Object>> keys) {
        return IntStream.iterate(0, from -> from < keys.size(), from -> from + READ_BACK_CHUNK)
                .mapToObj(from -> keys.subList(from, Math.min(keys.size(), from + READ_BACK_CHUNK)))
                .toList();
    }

    /** From here on a masked column's real values are gone; what changed was told from them. */
    private static DataChange.Row toRow(List<String> row, List<String> after, Target target) {
        var changed = new ArrayList<Integer>();
        if (after != null) {
            for (int i = 0; i < target.kept().size(); i++) {
                int column = target.kept().get(i);
                if (!Objects.equals(row.get(column), after.get(column))) {
                    changed.add(i);
                }
            }
        }
        return new DataChange.Row(recorded(row, target),
                after == null ? null : recorded(after, target), changed);
    }

    /** The kept columns of a row, masked. */
    private static List<String> recorded(List<String> row, Target target) {
        var out = new ArrayList<String>(target.kept().size());
        for (int i : target.kept()) {
            var mask = target.masks().get(i);
            out.add(mask == null ? row.get(i)
                    : ColumnMasker.apply(mask.strategy(), row.get(i), mask.params()));
        }
        return out;
    }

    /** The mask of each column, or {@code null}. */
    private List<ColumnMaskResolver.AppliedMask> masks(ResultSetMetaData meta) throws SQLException {
        var asInResults = ColumnMaskResolver.build(meta, request.restrictedColumns(),
                request.columnMasks());
        var masks = new ArrayList<ColumnMaskResolver.AppliedMask>(meta.getColumnCount());
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            masks.add(asInResults.maskFor(i));
        }
        return masks;
    }

    /**
     * Zero-based positions of the columns that are recorded. A denied column is left out: a read of
     * it is refused, and a write must not become a way to learn even whether it is empty or changed.
     */
    private List<Integer> keptColumns(ResultSetMetaData meta) throws SQLException {
        var denied = ColumnMaskResolver.build(meta, request.deniedColumns(), List.of());
        return IntStream.range(0, meta.getColumnCount())
                .filter(i -> !denied.isMasked(i + 1)).boxed().toList();
    }

    private static List<String> columnNames(ResultSetMetaData meta) throws SQLException {
        var names = new ArrayList<String>(meta.getColumnCount());
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            names.add(meta.getColumnLabel(i));
        }
        return names;
    }

    /** The key when every part of it was read, else none. */
    private static List<String> usableKey(List<String> columns, List<String> primaryKey) {
        return indexesOf(columns, primaryKey).size() == primaryKey.size() ? primaryKey : List.of();
    }

    /** Zero-based positions of {@code names}; a name that is not a column is left out. */
    private static List<Integer> indexesOf(List<String> columns, List<String> names) {
        var indexes = new ArrayList<Integer>(names.size());
        for (var name : names) {
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).equalsIgnoreCase(name)) {
                    indexes.add(i);
                    break;
                }
            }
        }
        return indexes;
    }

    /** The key as it was bound, not its text: a server can print two keys alike. */
    private static List<Object> comparable(List<Object> key) {
        return key.stream()
                .<Object>map(value -> value instanceof byte[] bytes ? ByteBuffer.wrap(bytes) : value)
                .toList();
    }

    private static long estimate(List<String> row) {
        return ResultByteEstimator.estimateRow(new ArrayList<>(row));
    }

    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, args, LocaleContextHolder.getLocale());
    }
}
