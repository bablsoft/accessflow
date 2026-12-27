package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.QueryType;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Everything one submission asks for: the {@link Step}s it runs, in order. A plain statement is a
 * batch of one step holding one operation; {@code ;}-separated statements, a {@code bulkWrite} and
 * a JSON {@code update}/{@code delete} command with several elements produce more.
 *
 * <p>Steps always run in submission order. Outside a transaction nothing is rolled back: a failed
 * {@linkplain Step#ordered() ordered} step stops the batch with its earlier operations applied.
 * {@code transactional} marks a {@code BEGIN … COMMIT} envelope, which runs all-or-nothing.
 *
 * @param statements the submitted statements the steps were parsed from, without the envelope
 */
record MongoBatch(List<Step> steps, boolean transactional, List<String> statements) {

    /**
     * One submitted statement.
     *
     * @param ordered {@code false} for an unordered bulk write: every operation is attempted even
     *                after one fails
     */
    record Step(List<MongoCommand> operations, boolean ordered) {

        Step {
            operations = List.copyOf(operations);
        }
    }

    MongoBatch {
        steps = List.copyOf(steps);
        statements = List.copyOf(statements);
    }

    /** Every operation in execution order — the numbering failures are reported in. */
    List<MongoCommand> operations() {
        var all = new ArrayList<MongoCommand>();
        for (var step : steps) {
            all.addAll(step.operations());
        }
        return all;
    }

    /** One operation outside a transaction: the engine's ordinary single-command path. */
    boolean isSingle() {
        return !transactional && steps.size() == 1 && steps.get(0).operations().size() == 1;
    }

    MongoCommand single() {
        if (!isSingle()) {
            throw new IllegalStateException("Not a single MongoDB command");
        }
        return steps.get(0).operations().get(0);
    }

    /**
     * The one {@link QueryType} the host sees. A batch can mix write kinds, so the strongest wins
     * ({@code DELETE} over {@code UPDATE} over {@code INSERT}): a routing policy keyed on deletes
     * must still see a batch that contains one.
     */
    QueryType queryType() {
        var operations = operations();
        var strongest = operations.get(0).operation().queryType();
        for (var command : operations) {
            var type = command.operation().queryType();
            if (rank(type) > rank(strongest)) {
                strongest = type;
            }
        }
        return strongest;
    }

    /**
     * Every kind of operation in the batch. The strongest one is a single answer; a routing policy
     * on updates must still see the updates in a batch that also deletes, and one on inserts the
     * insert an upsert makes.
     */
    Set<QueryType> queryTypes() {
        var types = EnumSet.noneOf(QueryType.class);
        for (var command : operations()) {
            types.addAll(command.queryTypes());
        }
        return types;
    }

    /** Lower-cased names of every collection the batch touches. */
    Set<String> collections() {
        var names = new LinkedHashSet<String>();
        for (var command : operations()) {
            names.add(command.collection().toLowerCase(Locale.ROOT));
        }
        return names;
    }

    /**
     * Whether every update and delete carries a filter. One unfiltered write makes the whole batch
     * unfiltered, and a batch of inserts has no filter at all.
     */
    boolean everyWriteIsFiltered() {
        boolean any = false;
        for (var command : operations()) {
            var type = command.operation().queryType();
            if (type != QueryType.UPDATE && type != QueryType.DELETE) {
                continue;
            }
            if (command.filter() == null || command.filter().isEmpty()) {
                return false;
            }
            any = true;
        }
        return any;
    }

    /** A copy with every operation rewritten, keeping the step structure. */
    MongoBatch map(UnaryOperator<MongoCommand> rewrite) {
        var mapped = new ArrayList<Step>(steps.size());
        for (var step : steps) {
            mapped.add(new Step(step.operations().stream().map(rewrite).toList(), step.ordered()));
        }
        return new MongoBatch(mapped, transactional, statements);
    }

    private static int rank(QueryType type) {
        return switch (type) {
            case DELETE -> 3;
            case UPDATE -> 2;
            case INSERT -> 1;
            default -> 0;
        };
    }
}
