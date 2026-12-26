package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnMasker;
import com.bablsoft.accessflow.core.api.DataChangeOrigin;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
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

/**
 * Records the rows one execution changes (#1656). Everything runs on the statement's own
 * connection inside its transaction: the rows are read {@code FOR UPDATE}, so nobody else can
 * change them before the commit, then the statement runs, then the same rows are read again by
 * primary key.
 *
 * <p>A statement that cannot be recorded fails the execution when the policy says so. Otherwise it
 * runs, and the record says that its values are missing and why.
 */
final class DataChangeCapture {

    private static final Logger log = LoggerFactory.getLogger(DataChangeCapture.class);
    private static final int READ_BACK_CHUNK = 200;
    private static final ColumnMaskResolver.AppliedMask HIDDEN =
            new ColumnMaskResolver.AppliedMask(MaskingStrategy.FULL, Map.of(), null);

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

    /** What was read before the statement ran. {@code keys} is empty without a primary key. */
    private record Before(List<String> columns, List<ColumnMaskResolver.AppliedMask> masks,
                          List<String> primaryKey, List<List<String>> rows,
                          List<List<Object>> keys, long bytes) {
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
        return switch (DataChangePlan.of(rewrite.sql())) {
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
            // Rows an EXPLAIN ANALYZE answers with are a plan, not a count.
            return DefaultQueryExecutor.runWrite(statement, request.queryType() != QueryType.OTHER);
        }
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
        try {
            before = attempt(connection, () -> readBefore(connection, rewrite, plan));
        } catch (NotRecordable cause) {
            failWhenRequired(cause);
            long affected = execute(connection, rewrite);
            if (affected > 0) {
                addUnrecorded(statementIndex, plan.operation(), plan.tableName(), affected, cause);
            }
            return affected;
        }
        long affected = execute(connection, rewrite);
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
            // Fails as well when the transaction itself is gone, and then so must the execution.
            connection.rollback(savepoint);
            throw new NotRecordable(DataChangeUnrecordedReason.READ_FAILED, ex);
        }
    }

    private void failWhenRequired(NotRecordable cause) {
        if (!policy.rejectUnrecordable()) {
            return;
        }
        var key = switch (cause.reason) {
            case UNSUPPORTED_STATEMENT -> "error.data_change.unsupported_statement";
            case UNSTABLE_ROWS -> "error.data_change.unstable_rows";
            case UPSERT -> "error.data_change.upsert";
            case REQUEST_GROUP -> "error.data_change.request_group";
            case TOO_MANY_ROWS -> "error.data_change.too_many_rows";
            case TOO_LARGE -> "error.data_change.too_large";
            case ROWS_DIFFER -> "error.data_change.rows_differ";
            case READ_FAILED -> throw new IllegalStateException("Only met without the policy", cause);
        };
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

    private Before readBefore(Connection connection, RowSecurityRewriter.RewriteResult rewrite,
                              DataChangePlan.Recordable plan) throws SQLException, NotRecordable {
        // Planned for from the start, recorded by a later change: until then a member is
        // unrecordable like any other statement the ledger cannot follow.
        if (request.dataChangeOrigin().kind() == DataChangeOrigin.Kind.REQUEST_GROUP_ITEM) {
            throw new NotRecordable(DataChangeUnrecordedReason.REQUEST_GROUP);
        }
        if (reader.anyVolatile(connection, plan.whereFunctions())) {
            throw new NotRecordable(DataChangeUnrecordedReason.UNSTABLE_ROWS);
        }
        try (PreparedStatement select = reader.prepareRead(connection, plan.lockingRead(),
                rewrite.binds())) {
            select.setMaxRows(remainingRows + 1);
            try (ResultSet rs = select.executeQuery()) {
                var meta = rs.getMetaData();
                var columns = columnNames(meta);
                var primaryKey = usableKey(columns, reader.primaryKey(connection, plan, meta));
                var keyIndexes = indexesOf(columns, primaryKey);
                var rows = new ArrayList<List<String>>();
                var keys = new ArrayList<List<Object>>();
                long bytes = 0;
                while (rs.next()) {
                    if (rows.size() >= remainingRows) {
                        throw new NotRecordable(DataChangeUnrecordedReason.TOO_MANY_ROWS);
                    }
                    var row = reader.readRow(rs, meta);
                    bytes += estimate(row);
                    if (bytes > remainingBytes) {
                        throw new NotRecordable(DataChangeUnrecordedReason.TOO_LARGE);
                    }
                    rows.add(row);
                    if (!keyIndexes.isEmpty()) {
                        keys.add(reader.readKey(rs, meta, keyIndexes));
                    }
                }
                return new Before(columns, masks(meta), primaryKey, rows, keys, bytes);
            }
        }
    }

    private void readAfter(Connection connection, DataChangePlan.Recordable plan, Before before,
                           long affected, int statementIndex) throws SQLException, NotRecordable {
        var state = afterState(plan, before);
        // More rows than were read: one appeared between the read and the statement. Fewer: the
        // database skipped some (a trigger), which only a read-back can show.
        if (affected > before.rows().size()
                || (affected < before.rows().size() && state != DataChangeAfterState.RECORDED)) {
            throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
        }
        if (before.rows().isEmpty()) {
            return;
        }
        var after = new HashMap<List<String>, List<String>>();
        long bytes = before.bytes();
        if (state == DataChangeAfterState.RECORDED || state == DataChangeAfterState.DELETED) {
            bytes = readBack(connection, plan, before, after);
        }
        // Equal counts do not prove equal rows: a deleted row that is still there was not deleted.
        if (state == DataChangeAfterState.DELETED && !after.isEmpty()) {
            throw new NotRecordable(DataChangeUnrecordedReason.ROWS_DIFFER);
        }
        var keyIndexes = indexesOf(before.columns(), before.primaryKey());
        var rows = before.rows().stream()
                .map(row -> toRow(row, after.get(pick(row, keyIndexes)), before.masks()))
                .toList();
        var columns = new ArrayList<DataChange.Column>(before.columns().size());
        for (int i = 0; i < before.columns().size(); i++) {
            columns.add(new DataChange.Column(before.columns().get(i), before.masks().get(i) != null));
        }
        changes.add(new DataChange(statementIndex, plan.tableName(), plan.operation(),
                before.primaryKey(), state, columns, rows));
        remainingRows -= rows.size();
        remainingBytes -= bytes;
    }

    private static DataChangeAfterState afterState(DataChangePlan.Recordable plan, Before before) {
        if (plan.operation() == DataChangeOperation.DELETE) {
            return DataChangeAfterState.DELETED;
        }
        if (before.primaryKey().isEmpty()) {
            return DataChangeAfterState.NO_PRIMARY_KEY;
        }
        boolean keyChanged = plan.updatedColumns().stream()
                .map(SqlParserServiceImpl::normalizeIdentifier)
                .anyMatch(updated -> before.primaryKey().stream().anyMatch(updated::equalsIgnoreCase));
        return keyChanged ? DataChangeAfterState.PRIMARY_KEY_CHANGED : DataChangeAfterState.RECORDED;
    }

    /**
     * Reads the captured rows again into {@code after}, by primary key, and returns the bytes of
     * both reads.
     */
    private long readBack(Connection connection, DataChangePlan.Recordable plan, Before before,
                          Map<List<String>, List<String>> after) throws SQLException, NotRecordable {
        var keyIndexes = indexesOf(before.columns(), before.primaryKey());
        long bytes = before.bytes();
        for (int from = 0; from < before.keys().size(); from += READ_BACK_CHUNK) {
            var chunk = before.keys().subList(from,
                    Math.min(before.keys().size(), from + READ_BACK_CHUNK));
            try (PreparedStatement select = reader.prepareReadByKey(connection, plan.tableName(),
                    before.primaryKey(), chunk);
                 ResultSet rs = select.executeQuery()) {
                var meta = rs.getMetaData();
                while (rs.next()) {
                    var row = reader.readRow(rs, meta);
                    bytes += estimate(row);
                    if (bytes > remainingBytes) {
                        throw new NotRecordable(DataChangeUnrecordedReason.TOO_LARGE);
                    }
                    after.put(pick(row, keyIndexes), row);
                }
            }
        }
        return bytes;
    }

    /** From here on a masked column's real values are gone; what changed was told from them. */
    private static DataChange.Row toRow(List<String> before, List<String> after,
                                        List<ColumnMaskResolver.AppliedMask> masks) {
        var changed = new ArrayList<Integer>();
        if (after != null) {
            for (int i = 0; i < before.size(); i++) {
                if (!Objects.equals(before.get(i), after.get(i))) {
                    changed.add(i);
                }
            }
        }
        return new DataChange.Row(masked(before, masks), after == null ? null : masked(after, masks),
                changed);
    }

    private static List<String> masked(List<String> row, List<ColumnMaskResolver.AppliedMask> masks) {
        var out = new ArrayList<String>(row.size());
        for (int i = 0; i < row.size(); i++) {
            var mask = masks.get(i);
            out.add(mask == null ? row.get(i)
                    : ColumnMasker.apply(mask.strategy(), row.get(i), mask.params()));
        }
        return out;
    }

    /**
     * The mask of each column, or {@code null}. A denied column is fully masked whatever policy
     * applies to it: a read of it is refused, and a write must not become the way around that.
     */
    private List<ColumnMaskResolver.AppliedMask> masks(ResultSetMetaData meta) throws SQLException {
        var asInResults = ColumnMaskResolver.build(meta, request.restrictedColumns(),
                request.columnMasks());
        var denied = ColumnMaskResolver.build(meta, request.deniedColumns(), List.of());
        var masks = new ArrayList<ColumnMaskResolver.AppliedMask>(meta.getColumnCount());
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            masks.add(denied.isMasked(i) ? HIDDEN : asInResults.maskFor(i));
        }
        return masks;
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

    private static List<String> pick(List<String> row, List<Integer> indexes) {
        return indexes.stream().map(row::get).toList();
    }

    private static long estimate(List<String> row) {
        return ResultByteEstimator.estimateRow(new ArrayList<>(row));
    }

    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, args, LocaleContextHolder.getLocale());
    }
}
