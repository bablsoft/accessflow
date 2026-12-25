package com.bablsoft.accessflow.engine.couchbase;

import com.bablsoft.accessflow.core.api.MaskingStrategy;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What {@link CouchbaseMaskScan} found out about one {@code SELECT}: where the statement itself
 * carries a masked field to, beyond what the name of a result field says.
 * {@link CouchbaseResultMapper} applies it together with its own matching by name, and a value is
 * masked when either says so.
 *
 * @param active      the statement was read; {@code false} leaves the mapper exactly as it is
 *                    without a plan
 * @param maskAll     the scan could not tell which output a masked value reaches: every value of
 *                    the result is {@code ***}
 * @param opaque      as {@code maskAll}, and the names of the result fields may themselves come
 *                    from masked data ({@code SELECT RAW}, a spread of a computed object): every
 *                    row is the single column {@code value}
 * @param unwrap      the statement is a bare {@code SELECT *} over one keyspace, the only shape
 *                    whose rows the mapper may unwrap from under the keyspace alias
 * @param relocated   a document or sub-document can come back under another path than it has in
 *                    its keyspace: a rule then follows its field name to any depth
 * @param spread      some result fields are not named by the statement ({@code *},
 *                    {@code alias.*}, a {@code RAW} document), so a name in {@code columns} may
 *                    also be a field the statement never renamed
 * @param maskUnnamed a masked value is returned without a name of its own, under the server's
 *                    {@code $1}, {@code $2}, … — every such field is {@code ***}
 * @param columns     result field (lower-cased) → the mask of the select item it is
 * @param names       alias (lower-cased) the statement gave a masked value below the top level —
 *                    in a sub-query, a {@code WITH} item, a {@code LET} — followed to any depth
 * @param fields      field name (lower-cased) of every rule that reaches the documents the
 *                    statement reads → its mask, followed to any depth when {@code relocated}
 * @param policyIds   the policies behind {@code maskAll} / {@code opaque}
 */
record CouchbaseMaskPlan(boolean active, boolean maskAll, boolean opaque, boolean unwrap,
                         boolean relocated, boolean spread, boolean maskUnnamed,
                         Map<String, Mask> columns, Map<String, Mask> names,
                         Map<String, Mask> fields, Set<UUID> policyIds) {

    /** No plan: the mapper matches by the name of a result field only, as it always did. */
    static final CouchbaseMaskPlan NONE = new CouchbaseMaskPlan(false, false, false, true, false,
            false, false, Map.of(), Map.of(), Map.of(), Set.of());

    CouchbaseMaskPlan {
        columns = Map.copyOf(columns);
        names = Map.copyOf(names);
        fields = Map.copyOf(fields);
        policyIds = Set.copyOf(policyIds);
    }

    /** Every value of the result is {@code ***}; the result keeps its field names. */
    static CouchbaseMaskPlan maskingAll(Set<UUID> policyIds) {
        return new CouchbaseMaskPlan(true, true, false, false, false, false, false, Map.of(),
                Map.of(), Map.of(), policyIds);
    }

    /** Every row is the single column {@code value}, holding {@code ***}. */
    static CouchbaseMaskPlan opaque(Set<UUID> policyIds) {
        return new CouchbaseMaskPlan(true, true, true, false, false, false, false, Map.of(),
                Map.of(), Map.of(), policyIds);
    }

    /**
     * How one value is rendered.
     *
     * @param strategy  the strategy of the policy on the field the value comes from, or
     *                  {@link MaskingStrategy#FULL} for a value computed from it
     * @param params    the strategy's parameters
     * @param policyIds the policies the mask stands for, for the audit record
     */
    record Mask(MaskingStrategy strategy, Map<String, String> params, Set<UUID> policyIds) {

        Mask {
            params = Map.copyOf(params);
            policyIds = Set.copyOf(policyIds);
        }

        static Mask full(Set<UUID> policyIds) {
            return new Mask(MaskingStrategy.FULL, Map.of(), policyIds);
        }

        boolean rendersLike(Mask other) {
            return strategy == other.strategy && params.equals(other.params);
        }
    }
}
