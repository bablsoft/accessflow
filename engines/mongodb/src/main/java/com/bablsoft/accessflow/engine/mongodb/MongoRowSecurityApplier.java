package com.bablsoft.accessflow.engine.mongodb;

import com.bablsoft.accessflow.core.api.EngineMessages;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RowSecurityClassification;
import com.bablsoft.accessflow.core.api.RowSecurityDirective;
import com.bablsoft.accessflow.core.api.RowSecurityOperator;
import com.bablsoft.accessflow.core.api.UnrewritableRowSecurityException;
import org.bson.BsonBinary;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Applies resolved row-security predicates to a parsed {@link MongoCommand} at parity with the SQL
 * {@code RowSecurityRewriter}: each {@link RowSecurityDirective} whose {@code tableRef} matches the
 * target collection becomes a filter fragment ({@code EQUALS → {f:v}}, {@code IN → {f:{$in:[…]}}},
 * …; an empty value list is the fail-closed deny-all). Fragments are {@code $and}-combined and:
 * <ul>
 *   <li>find / count / distinct / update / delete → merged into the operation filter;</li>
 *   <li>aggregate → prepended as a {@code $match} stage; a pipeline that joins a policied
 *       collection is rejected, since the filter does not reach what a join reads;</li>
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

    /** Longer text is no number, boolean, ObjectId or UUID; skipping it bounds the parsing. */
    private static final int MAX_TYPED_VALUE_LENGTH = 64;

    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");

    private final EngineMessages messages;

    MongoRowSecurityApplier(EngineMessages messages) {
        this.messages = messages;
    }

    Applied apply(MongoCommand command, List<RowSecurityDirective> directives) {
        rejectUnfilteredSources(command, directives);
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

    /**
     * The filter is merged into the command's own collection only. A collection the pipeline
     * joins ({@code $lookup}, {@code $graphLookup}, {@code $unionWith}) is read unfiltered, so a
     * policy on one refuses the pipeline — also when it is the command's own collection joined a
     * second time. A source the pipeline does not name could be any collection, so it is refused
     * under any policy at all.
     */
    private void rejectUnfilteredSources(MongoCommand command,
                                         List<RowSecurityDirective> directives) {
        if (directives == null || directives.isEmpty()) {
            return;
        }
        for (var source : MongoPipelineSources.of(command.pipeline())) {
            boolean policied = MongoPipelineSources.UNKNOWN.equals(source)
                    || directives.stream().anyMatch(d -> matchesCollection(d.tableRef(), source));
            if (policied) {
                throw new UnrewritableRowSecurityException(
                        messages.get("error.row_security_subselect_unsupported"));
            }
        }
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
            // Fail-closed: a predicate no document can satisfy (every document has an _id).
            return new Document(field, new Document("$exists", false));
        }
        var first = values.get(0);
        return switch (directive.operator()) {
            case IS_NULL -> new Document(field, null); // unreachable (handled above)
            case EQUALS -> new Document(field, first);
            case NOT_EQUALS -> excluding(field, List.of(first));
            case LESS_THAN -> new Document(field, new Document("$lt", first));
            case LESS_THAN_OR_EQUAL -> new Document(field, new Document("$lte", first));
            case GREATER_THAN -> new Document(field, new Document("$gt", first));
            case GREATER_THAN_OR_EQUAL -> new Document(field, new Document("$gte", first));
            case IN -> new Document(field, new Document("$in", values));
            case NOT_IN -> new Document(field, new Document("$nin", everyForm(values)));
        };
    }

    private static Document excluding(String field, List<Object> values) {
        var forms = everyForm(values);
        return new Document(field, forms.size() == 1
                ? new Document("$ne", forms.get(0))
                : new Document("$nin", forms));
    }

    /**
     * MongoDB compares by BSON type and a policy value is text, so {@code {$ne: "5"}} matches a
     * document whose field is the number 5: a negated predicate on a non-string field would let
     * every document through. Each text value is therefore also excluded as the number, boolean,
     * ObjectId and UUID it can stand for. The list only grows, so the predicate only narrows.
     * Positive operators need no such care: a type they do not match stays hidden.
     */
    private static List<Object> everyForm(List<Object> values) {
        var forms = new LinkedHashSet<Object>();
        for (var value : values) {
            forms.add(value);
            if (value instanceof String text && text.length() <= MAX_TYPED_VALUE_LENGTH) {
                addTypedForms(text.strip(), forms);
            }
        }
        return List.copyOf(forms);
    }

    private static void addTypedForms(String text, Set<Object> forms) {
        addNumber(text, forms);
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false")) {
            forms.add(Boolean.parseBoolean(text));
        }
        if (ObjectId.isValid(text)) {
            forms.add(new ObjectId(text));
        }
        if (CANONICAL_UUID.matcher(text).matches()) {
            forms.add(new BsonBinary(UUID.fromString(text)));
        }
    }

    /** MongoDB compares numbers by value across its numeric types, so one form per value is enough. */
    private static void addNumber(String text, Set<Object> forms) {
        BigDecimal number;
        try {
            number = new BigDecimal(text);
        } catch (NumberFormatException notANumber) {
            return;
        }
        try {
            forms.add(number.longValueExact());
            return;
        } catch (ArithmeticException fractionalOrTooLarge) {
            // Falls through to the decimal and floating-point forms.
        }
        try {
            forms.add(new Decimal128(number));
        } catch (NumberFormatException outOfRange) {
            // Not a value a decimal field can hold.
        }
        // A double field holds the nearest binary value, which is not the decimal one.
        double binary = number.doubleValue();
        if (Double.isFinite(binary)) {
            forms.add(binary);
        }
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
     * A directive's {@code tableRef} matches the collection when it is the collection name, or
     * ends with it after a dot ({@code "mydb.users"} matches {@code users}), case-insensitively.
     * A collection name may itself contain dots ({@code fs.files}), so the name is compared whole
     * rather than by its last segment.
     */
    static boolean matchesCollection(String tableRef, String collection) {
        if (tableRef == null || collection == null) {
            return false;
        }
        var ref = tableRef.toLowerCase(Locale.ROOT).trim();
        var name = collection.toLowerCase(Locale.ROOT).trim();
        return ref.equals(name) || ref.endsWith("." + name);
    }
}
