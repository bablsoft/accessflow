package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.bson.Document;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Applies resolved row-security predicates to a parsed {@link MongoCommand} at parity with the SQL
 * {@code RowSecurityRewriter}: each {@link RowSecurityDirective} whose {@code tableRef} matches the
 * target collection becomes a filter fragment ({@code EQUALS → {f:v}}, {@code IN → {f:{$in:[…]}}},
 * …; an empty value list is the fail-closed deny-all). Fragments are {@code $and}-combined and:
 * <ul>
 *   <li>find / count / distinct / update / delete → merged into the operation filter;</li>
 *   <li>aggregate → prepended as a {@code $match} stage; a stage that reads a policied collection
 *       on its own ({@code $lookup}, {@code $graphLookup}, {@code $unionWith}, at any depth) is
 *       rejected (HTTP 422), since the {@code $match} filters the outer stream only;</li>
 *   <li>insert or upsert into a policied collection → rejected (HTTP 422), since an insert cannot
 *       be filtered;</li>
 *   <li>DDL → unaffected.</li>
 * </ul>
 */
class MongoRowSecurityApplier {

    record Applied(MongoCommand command, Set<UUID> appliedPolicyIds) {
    }

    record AppliedBatch(MongoBatch batch, Set<UUID> appliedPolicyIds) {
    }

    private final EngineMessages messages;

    MongoRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    Applied apply(MongoCommand command, List<RowSecurityDirective> directives) {
        rejectStagesReadingPolicied(command, directives);
        var matching = matching(command, directives);
        if (matching.isEmpty()) {
            return new Applied(command, Set.of());
        }
        var policyIds = new LinkedHashSet<UUID>();
        var fragments = new ArrayList<Document>(matching.size());
        for (var directive : matching) {
            fragments.add(toFragment(directive));
            policyIds.add(directive.policyId());
        }
        var rlsFilter = combine(fragments);
        var rewritten = switch (command.operation()) {
            case FIND, COUNT_DOCUMENTS, DISTINCT, DELETE_ONE, DELETE_MANY ->
                    command.withFilter(and(command.filter(), rlsFilter));
            case UPDATE_ONE, UPDATE_MANY, REPLACE_ONE, FIND_ONE_AND_UPDATE -> {
                if (command.isUpsert()) {
                    // An upsert that matches nothing inserts, and an insert cannot be filtered.
                    throw new UnrewritableRowSecurityException(
                            messages.get("error.row_security_mongo_upsert_unsupported",
                                    command.collection()));
                }
                yield command.withFilter(and(command.filter(), rlsFilter));
            }
            case AGGREGATE -> command.withPipeline(prependMatch(command.pipeline(), rlsFilter));
            case INSERT_ONE, INSERT_MANY -> throw new UnrewritableRowSecurityException(
                    messages.get("error.row_security_mongo_insert_unsupported",
                            command.collection()));
            case CREATE_COLLECTION, CREATE_INDEX, DROP_COLLECTION, DROP_INDEX -> command;
        };
        return new Applied(rewritten, policyIds);
    }

    /**
     * Rewrite every operation of a batch. The whole batch is rewritten before any of it runs, so an
     * operation that cannot be filtered rejects the submission with nothing written.
     */
    AppliedBatch applyAll(MongoBatch batch, List<RowSecurityDirective> directives) {
        var policyIds = new LinkedHashSet<UUID>();
        var rewritten = batch.map(command -> {
            var applied = apply(command, directives);
            policyIds.addAll(applied.appliedPolicyIds());
            return applied.command();
        });
        return new AppliedBatch(rewritten, policyIds);
    }

    /**
     * Classify a batch from its operations' verdicts: one operation that fails closed rejects the
     * batch, and it denies everything only when no operation would run filtered.
     */
    RowSecurityClassification classify(String engineId, MongoBatch batch,
                                       List<RowSecurityDirective> directives) {
        var policyIds = new LinkedHashSet<UUID>();
        boolean filtered = false;
        boolean denied = false;
        for (var command : batch.operations()) {
            var verdict = classify(engineId, command, directives);
            switch (verdict.outcome()) {
                case FAIL_CLOSED -> {
                    return verdict;
                }
                case APPLIED -> filtered = true;
                case DENY_ALL -> denied = true;
                default -> { /* not applicable to this operation */ }
            }
            policyIds.addAll(verdict.appliedPolicyIds());
        }
        if (filtered) {
            return RowSecurityClassification.applied(engineId, policyIds);
        }
        return denied
                ? RowSecurityClassification.denyAll(engineId, policyIds)
                : RowSecurityClassification.notApplicable(engineId);
    }

    /** The directives whose {@code tableRef} targets this command's collection. */
    private List<RowSecurityDirective> matching(MongoCommand command,
                                                List<RowSecurityDirective> directives) {
        var matching = new ArrayList<RowSecurityDirective>();
        if (directives != null) {
            for (var directive : directives) {
                if (matchesCollection(directive.tableRef(), command.collection())) {
                    matching.add(directive);
                }
            }
        }
        return matching;
    }

    /**
     * Classify what {@link #apply} would do to this command without mutating or executing anything
     * (issue AF-630). Runs the same rewrite and reads the outcome off it, so the classification can
     * never drift from the enforcement it predicts.
     */
    RowSecurityClassification classify(String engineId, MongoCommand command,
                                       List<RowSecurityDirective> directives) {
        var matching = matching(command, directives);
        try {
            var applied = apply(command, directives);
            if (matching.isEmpty()) {
                return RowSecurityClassification.notApplicable(engineId);
            }
            if (command.operation().queryType() == QueryType.DDL) {
                // DDL against a policied collection reads and affects no documents, so nothing is
                // filtered. Reporting APPLIED here would land every historical DDL row in the
                // simulator's "newly filtered" count.
                return RowSecurityClassification.notApplicable(engineId);
            }
            return deniesEverything(matching)
                    ? RowSecurityClassification.denyAll(engineId, applied.appliedPolicyIds())
                    : RowSecurityClassification.applied(engineId, applied.appliedPolicyIds());
        } catch (UnrewritableRowSecurityException ex) {
            return RowSecurityClassification.failClosed(engineId, ex.getMessage());
        }
    }

    /**
     * True when any matching directive resolved to no values — {@link #toFragment} turns that into
     * a predicate no document can satisfy, so the submitter would see nothing. {@code IS_NULL} is
     * unary and is excluded: it carries no values by design.
     */
    private static boolean deniesEverything(List<RowSecurityDirective> matching) {
        for (var directive : matching) {
            if (directive.operator() != RowSecurityOperator.IS_NULL && directive.values().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static Document toFragment(RowSecurityDirective directive) {
        var field = directive.columnName();
        var values = directive.values();
        if (directive.operator() == RowSecurityOperator.IS_NULL) {
            // Soft-delete read filter (AF-499): match documents whose field is null or absent.
            return new Document(field, null);
        }
        if (values.isEmpty()) {
            // Fail-closed: a predicate no document can satisfy (every document has an _id). Not
            // on the policy field — a document without that field would satisfy it.
            return new Document("_id", new Document("$exists", false));
        }
        var first = values.get(0);
        return switch (directive.operator()) {
            case IS_NULL -> new Document(field, null); // unreachable (handled above)
            case EQUALS -> new Document(field, first);
            case NOT_EQUALS -> negated(field, "$ne", first, values);
            case LESS_THAN -> new Document(field, new Document("$lt", first));
            case LESS_THAN_OR_EQUAL -> new Document(field, new Document("$lte", first));
            case GREATER_THAN -> new Document(field, new Document("$gt", first));
            case GREATER_THAN_OR_EQUAL -> new Document(field, new Document("$gte", first));
            case IN -> new Document(field, new Document("$in", values));
            case NOT_IN -> negated(field, "$nin", values, values);
        };
    }

    /**
     * {@code $ne} and {@code $nin} also match a document where the field is missing or holds
     * another BSON type — the number 5 is not equal to the string {@code "5"} — so on their own
     * they let every such document through. A negated policy therefore also requires the field to
     * hold the type it is compared with: a document the comparison cannot speak for is not shown.
     */
    private static Document negated(String field, String operator, Object operand,
                                    List<Object> values) {
        var condition = new Document(operator, operand);
        var types = bsonTypes(values);
        if (types.isEmpty()) {
            condition.append("$exists", true);
        } else {
            condition.append("$type", types.size() == 1 ? types.get(0) : types);
        }
        return new Document(field, condition);
    }

    /** The {@code $type} aliases of the compared values, or empty when one of them has none. */
    private static List<String> bsonTypes(List<Object> values) {
        var types = new LinkedHashSet<String>();
        for (var value : values) {
            switch (value) {
                case String ignored -> types.add("string");
                case Boolean ignored -> types.add("bool");
                case Number ignored -> types.add("number");
                case null, default -> {
                    return List.of();
                }
            }
        }
        return List.copyOf(types);
    }

    // ---- stages that read a collection on their own ---------------------------------------------

    /**
     * {@code $lookup}, {@code $graphLookup} and {@code $unionWith} read a collection — the
     * pipeline's own or another — past the {@code $match} this class prepends, which filters the
     * outer stream only. One that reads a policied collection cannot be filtered from here, so the
     * aggregation is refused. They are found at any depth: inside {@code $facet}, or inside another
     * such stage's own pipeline.
     */
    private void rejectStagesReadingPolicied(MongoCommand command,
                                             List<RowSecurityDirective> directives) {
        if (command.operation() != MongoOperation.AGGREGATE || directives == null
                || directives.isEmpty() || command.pipeline() == null) {
            return;
        }
        var collections = new LinkedHashSet<String>();
        if (!collectStageCollections(command.pipeline(), collections)) {
            // A stage names its collection in a form this class cannot read.
            throw new UnrewritableRowSecurityException(messages.get(
                    "error.row_security_mongo_stage_unsupported",
                    directives.get(0).tableRef()));
        }
        for (var collection : collections) {
            for (var directive : directives) {
                if (matchesCollection(directive.tableRef(), collection)) {
                    throw new UnrewritableRowSecurityException(messages.get(
                            "error.row_security_mongo_stage_unsupported", collection));
                }
            }
        }
    }

    /** @return {@code false} when a stage's collection is not a plain name */
    private static boolean collectStageCollections(Object node, Set<String> out) {
        if (node instanceof List<?> list) {
            for (var element : list) {
                if (!collectStageCollections(element, out)) {
                    return false;
                }
            }
            return true;
        }
        if (!(node instanceof Document document)) {
            return true;
        }
        for (var entry : document.entrySet()) {
            var value = entry.getValue();
            boolean known = switch (entry.getKey()) {
                case "$lookup", "$graphLookup" -> value instanceof Document stage
                        && addCollection(stage.get("from"), stage.containsKey("from"), out);
                case "$unionWith" -> value instanceof Document stage
                        ? addCollection(stage.get("coll"), stage.containsKey("coll"), out)
                        : addCollection(value, true, out);
                default -> true;
            };
            if (!known || !collectStageCollections(value, out)) {
                return false;
            }
        }
        return true;
    }

    /** A stage with no collection at all ({@code $lookup} over {@code $documents}) reads none. */
    private static boolean addCollection(Object name, boolean present, Set<String> out) {
        if (!present) {
            return true;
        }
        if (name instanceof String collection) {
            out.add(collection);
            return true;
        }
        return false;
    }

    private static Document combine(List<Document> fragments) {
        return fragments.size() == 1 ? fragments.get(0) : new Document("$and", fragments);
    }

    private static Document and(Document existing, Document rls) {
        if (existing == null || existing.isEmpty()) {
            return rls;
        }
        return new Document("$and", List.of(existing, rls));
    }

    private static List<Document> prependMatch(List<Document> pipeline, Document rls) {
        var combined = new ArrayList<Document>(pipeline.size() + 1);
        combined.add(new Document("$match", rls));
        combined.addAll(pipeline);
        return combined;
    }

    /**
     * A directive's {@code tableRef} matches the collection when it is the collection name, or the
     * name behind a database prefix ({@code "mydb.users" → "users"}), case-insensitively. A
     * collection name may itself contain dots ({@code app.events}), so the name is compared whole
     * — cutting the reference at its last dot would leave such a collection without any policy.
     */
    static boolean matchesCollection(String tableRef, String collection) {
        if (tableRef == null || collection == null) {
            return false;
        }
        var ref = tableRef.toLowerCase(Locale.ROOT).trim();
        var name = collection.toLowerCase(Locale.ROOT).trim();
        return !name.isEmpty() && (ref.equals(name) || ref.endsWith("." + name));
    }
}
