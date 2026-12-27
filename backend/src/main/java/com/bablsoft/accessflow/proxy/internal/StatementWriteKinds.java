package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.QueryType;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.insert.ConflictActionType;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.merge.Merge;
import net.sf.jsqlparser.statement.merge.MergeDelete;
import net.sf.jsqlparser.statement.merge.MergeInsert;
import net.sf.jsqlparser.statement.merge.MergeSide;
import net.sf.jsqlparser.statement.merge.MergeUpdate;
import net.sf.jsqlparser.statement.upsert.Upsert;

import java.util.EnumSet;
import java.util.Set;

/**
 * Every kind of write one statement makes, beside the single {@link QueryType} it is classified
 * as. An upsert is an {@code INSERT} that updates the rows already there, {@code INSERT OVERWRITE}
 * and {@code REPLACE} remove rows first, and a {@code MERGE} — classified {@code OTHER} — inserts,
 * updates and deletes by its branches. A routing policy on updates or deletes has to see them, so
 * the parser reports these kinds as {@code SqlParseResult.statementTypes}.
 */
final class StatementWriteKinds {

    private StatementWriteKinds() {
    }

    /** The statement's own {@code type} plus each further kind of write it makes. */
    static Set<QueryType> of(Statement statement, QueryType type) {
        var kinds = EnumSet.of(type);
        switch (statement) {
            case Insert insert -> addInsertKinds(insert, kinds);
            case Upsert upsert -> addUpsertKinds(upsert, kinds);
            case Merge merge -> addMergeKinds(merge, kinds);
            default -> { /* one kind of write, or none */ }
        }
        return kinds;
    }

    /**
     * The kinds among {@link #of} that reach only rows the statement singles out although it has
     * no {@code WHERE}: an upsert updates, and {@code REPLACE} deletes, just the rows its keys
     * collide with, and a {@code MERGE} branch acts on the rows its {@code ON} condition matched.
     * A reader asking whether the update or the delete is a blanket one must not take them for one.
     * {@code INSERT OVERWRITE} is a blanket delete and is not listed, nor is a {@code MERGE} whose
     * branches the parser did not keep, nor one that writes the rows its source did not match.
     */
    static Set<QueryType> filtered(Statement statement) {
        var kinds = EnumSet.noneOf(QueryType.class);
        switch (statement) {
            case Insert insert -> {
                if (updatesOnConflict(insert)) {
                    kinds.add(QueryType.UPDATE);
                }
            }
            case Upsert upsert -> {
                addUpsertKinds(upsert, kinds);
                kinds.remove(QueryType.INSERT);
            }
            case Merge merge -> addFilteredMergeKinds(merge, kinds);
            default -> { /* its own WHERE, or none, is all there is */ }
        }
        return kinds;
    }

    /**
     * A branch for target rows the source did not match ({@code WHEN NOT MATCHED BY SOURCE}) acts
     * on everything outside the join, so only a predicate of its own narrows it. A kind is filtered
     * when every branch that makes it is.
     */
    private static void addFilteredMergeKinds(Merge merge, Set<QueryType> kinds) {
        var operations = merge.getOperations();
        if (operations == null) {
            return;
        }
        var blanket = EnumSet.noneOf(QueryType.class);
        for (var operation : operations) {
            switch (operation) {
                case MergeInsert ignored -> { /* adds rows, changes none */ }
                case MergeDelete delete ->
                        (narrowed(delete.getSide(), delete.getAndPredicate()) ? kinds : blanket)
                                .add(QueryType.DELETE);
                case MergeUpdate update -> {
                    var target = narrowed(update.getSide(), update.getAndPredicate())
                            ? kinds : blanket;
                    target.add(QueryType.UPDATE);
                    if (update.getDeleteWhereCondition() != null) {
                        target.add(QueryType.DELETE);
                    }
                }
                default -> blanket.addAll(Set.of(QueryType.UPDATE, QueryType.DELETE));
            }
        }
        kinds.removeAll(blanket);
    }

    private static boolean narrowed(MergeSide side, Expression andPredicate) {
        return side != MergeSide.SOURCE || andPredicate != null;
    }

    private static boolean updatesOnConflict(Insert insert) {
        var conflict = insert.getConflictAction();
        boolean doUpdate = conflict != null
                && conflict.getConflictActionType() == ConflictActionType.DO_UPDATE;
        return doUpdate || insert.isUseDuplicate() || insert.getDuplicateAction() != null;
    }

    private static void addInsertKinds(Insert insert, Set<QueryType> kinds) {
        if (insert.isOverwrite()) {
            kinds.add(QueryType.DELETE);
        }
        if (updatesOnConflict(insert)) {
            kinds.add(QueryType.UPDATE);
        }
    }

    /** {@code REPLACE} deletes the row in the way and inserts; every other form inserts or updates. */
    private static void addUpsertKinds(Upsert upsert, Set<QueryType> kinds) {
        kinds.add(QueryType.INSERT);
        switch (upsert.getUpsertType()) {
            case REPLACE, REPLACE_SET, INSERT_OR_REPLACE -> kinds.add(QueryType.DELETE);
            case UPSERT -> kinds.add(QueryType.UPDATE);
            default -> { /* INSERT OR ABORT / FAIL / IGNORE / ROLLBACK only ever insert */ }
        }
        if (upsert.getDuplicateAction() != null || upsert.getDuplicateUpdateSets() != null) {
            kinds.add(QueryType.UPDATE);
        }
    }

    private static void addMergeKinds(Merge merge, Set<QueryType> kinds) {
        var operations = merge.getOperations();
        if (operations == null || operations.isEmpty()) {
            // Branches the parser did not keep: a MERGE can make any of the three.
            kinds.addAll(Set.of(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE));
            return;
        }
        for (var operation : operations) {
            switch (operation) {
                case MergeInsert ignored -> kinds.add(QueryType.INSERT);
                case MergeDelete ignored -> kinds.add(QueryType.DELETE);
                case MergeUpdate update -> {
                    kinds.add(QueryType.UPDATE);
                    if (update.getDeleteWhereCondition() != null) {
                        kinds.add(QueryType.DELETE); // Oracle: UPDATE … DELETE WHERE …
                    }
                }
                default -> kinds.addAll(
                        Set.of(QueryType.INSERT, QueryType.UPDATE, QueryType.DELETE));
            }
        }
    }
}
