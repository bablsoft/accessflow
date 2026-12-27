package com.bablsoft.accessflow.proxy.internal;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.ColumnRefKeys;
import com.bablsoft.accessflow.core.api.ColumnReference;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.TableStatement;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides, from the statement itself, which output columns of a {@code SELECT} carry a masked or
 * restricted column — so a value is masked by the column it was read from, not by the name it is
 * returned under. Result-set metadata alone cannot say: an aliased column loses its name, and a
 * computed one loses its table as well.
 *
 * <p>The rule, in the order it is applied:
 * <ol>
 *   <li>A select item whose expression references a masked column is masked. A bare column keeps
 *       the covering policy's strategy; anything computed from it, and a whole-row read of its
 *       table, is {@linkplain Taint#derived() derived} and rendered as {@code ***}.</li>
 *   <li>A derived table or {@code WITH} item hands its masks on by output name. The names are kept
 *       for the whole statement and resolved to a fixed point, so a recursive {@code WITH} that
 *       carries a column round its own body is followed.</li>
 *   <li>Set operations are matched by position.</li>
 *   <li>A shape that cannot be decided masks every column; nothing is refused.</li>
 * </ol>
 *
 * <p>The column references are {@link SqlStatementInspector}'s, recorded per select item, so this
 * resolves a qualifier, a {@code WITH} name and a whole-row form exactly as the
 * {@code denied_columns} check does.
 */
final class StatementMaskAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(StatementMaskAnalyzer.class);

    /** Names only grow, so this bounds a statement no real query approaches. */
    private static final int MAX_ROUNDS = 32;

    /** The shortest identifier limit among the supported engines (Oracle before 12.2), in bytes. */
    private static final int SHORTEST_NAME_LIMIT = 30;

    private StatementMaskAnalyzer() {
    }

    /** One masking directive or restricted column; {@code directive} is null for the latter. */
    record MaskRef(ColumnRefKeys keys, ColumnMaskDirective directive) {
    }

    /**
     * The masks that reach an output. {@code derived} means the output is not the masked column's
     * own value — it was computed from it, or may be any of several columns.
     */
    record Taint(Set<MaskRef> masks, boolean derived) {

        static final Taint NONE = new Taint(Set.of(), false);

        static Taint of(Set<MaskRef> masks, boolean derived) {
            return masks.isEmpty() ? NONE : new Taint(Set.copyOf(masks), derived);
        }

        boolean isEmpty() {
            return masks.isEmpty();
        }

        Taint plus(Taint other) {
            if (other.isEmpty()) {
                return this;
            }
            if (isEmpty()) {
                return other;
            }
            var all = new LinkedHashSet<>(masks);
            all.addAll(other.masks);
            return new Taint(Set.copyOf(all), derived || other.derived);
        }

        Taint asDerived() {
            return isEmpty() || derived ? this : new Taint(masks, true);
        }
    }

    /** What a select body returns: slots in order, a set operation's branches, or unknown. */
    private sealed interface Shape permits Plain, Union, Opaque {
    }

    private record Plain(List<Slot> slots) implements Shape {
    }

    private record Union(List<Shape> branches) implements Shape {
    }

    private record Opaque() implements Shape {
    }

    private sealed interface Slot permits Fixed, Star {

        Taint taint();
    }

    /** One output column. {@code name} is the name an outer query can refer to it by, if any. */
    private record Fixed(String name, Taint taint) implements Slot {
    }

    /** A {@code *}: an unknown number of columns, which may carry any mask in {@code taint}. */
    private record Star(Taint taint) implements Slot {
    }

    /**
     * A derived table or WITH reference in a FROM clause: the name a {@code name.*} reaches it by,
     * its output slots when they could be lined up, and every mask it can return.
     */
    private record Source(String name, List<Slot> slots, Taint all) {
    }

    static StatementMaskPlan plan(String sql, List<String> restrictedColumns,
                                  List<ColumnMaskDirective> columnMasks) {
        var masks = maskRefs(restrictedColumns, columnMasks);
        if (masks.isEmpty()) {
            return StatementMaskPlan.NONE;
        }
        Statement statement;
        SqlStatementInspector.Inspection inspection;
        try {
            statement = parse(sql);
            inspection = SqlStatementInspector.inspect(statement);
        } catch (JSQLParserException | RuntimeException ex) {
            // The statement parsed when it was submitted, so this is not expected; without a
            // syntax tree no column can be shown to be clean.
            log.warn("Result masking could not read the statement; masking every column: {}",
                    ex.toString());
            return StatementMaskPlan.maskingAll(masks);
        }
        if (!(statement instanceof Select select)) {
            return StatementMaskPlan.NONE;
        }
        if (inspection.readsUnnamedData()) {
            // A function that runs SQL text or reads a relation by name can return a masked
            // column of a table the statement never mentions: no column can be shown to be clean.
            return StatementMaskPlan.maskingAll(masks);
        }
        var relevant = new ArrayList<MaskRef>();
        for (MaskRef mask : masks) {
            if (coversAny(mask, inspection.tables())) {
                relevant.add(mask);
            }
        }
        if (relevant.isEmpty()) {
            return StatementMaskPlan.NONE;
        }
        try {
            return new Analysis(relevant, inspection.selectItems()).run(select);
        } catch (RuntimeException ex) {
            // JSqlParser's accessors throw on a few shapes; a result is better masked than lost.
            log.warn("Result masking could not follow the statement; masking every column: {}",
                    ex.toString());
            return StatementMaskPlan.maskingAll(relevant);
        }
    }

    private static Statement parse(String sql) throws JSQLParserException {
        try {
            return CCJSqlParserUtil.parse(sql);
        } catch (JSQLParserException ex) {
            // The table preview quotes SQL Server identifiers as [dbo].[users], which the
            // submission parser does not read; nothing a user submits arrives in that form.
            return CCJSqlParserUtil.parse(sql, parser -> parser.withSquareBracketQuotation(true));
        }
    }

    private static List<MaskRef> maskRefs(List<String> restrictedColumns,
                                          List<ColumnMaskDirective> columnMasks) {
        var masks = new ArrayList<MaskRef>();
        if (columnMasks != null) {
            for (ColumnMaskDirective directive : columnMasks) {
                if (directive != null && directive.columnRef() != null
                        && !directive.columnRef().isBlank()) {
                    masks.add(new MaskRef(ColumnRefKeys.parse(directive.columnRef()), directive));
                }
            }
        }
        if (restrictedColumns != null) {
            for (String entry : restrictedColumns) {
                if (entry != null && !entry.isBlank()) {
                    masks.add(new MaskRef(ColumnRefKeys.parse(entry), null));
                }
            }
        }
        return masks;
    }

    /** A bare mask belongs to any table, including when the statement names none. */
    private static boolean coversAny(MaskRef mask, Set<String> tables) {
        if (mask.keys().table() == null) {
            return true;
        }
        for (String table : tables) {
            if (mask.keys().coversTable(SqlParserServiceImpl.normalizeIdentifier(table))) {
                return true;
            }
        }
        return false;
    }

    private static final class Analysis {

        private final List<MaskRef> relevant;
        private final Map<SelectItem<?>, SqlStatementInspector.ItemColumns> items;
        /** Output names of derived tables and WITH items, and their aliases, that carry a mask. */
        private final Map<String, Taint> names = new HashMap<>();
        /** What each WITH item returns, by its name, when that could be lined up. */
        private final Map<String, List<Slot>> withBodies = new HashMap<>();
        /** Every name a FROM item answers to: as a bare value such a name is a whole row. */
        private final Set<String> rowNames = new HashSet<>();
        private final Set<MaskRef> spill = new LinkedHashSet<>();
        private boolean changed;

        Analysis(List<MaskRef> relevant,
                 Map<SelectItem<?>, SqlStatementInspector.ItemColumns> items) {
            this.relevant = relevant;
            this.items = items;
        }

        StatementMaskPlan run(Select select) {
            Shape shape;
            int rounds = 0;
            do {
                changed = false;
                shape = shapeOf(select);
                rounds++;
            } while (changed && rounds < MAX_ROUNDS);
            if (changed) {
                return StatementMaskPlan.maskingAll(relevant);
            }
            if (!spill.isEmpty()) {
                return StatementMaskPlan.maskingAll(spill);
            }
            var settled = shape;
            return labels -> resolve(settled, labels);
        }

        private Taint[] resolve(Shape shape, String[] labels) {
            var out = new Taint[labels.length];
            var placed = place(shape, labels.length);
            if (placed == null) {
                // The select list and the result do not line up: no column can be shown clean.
                java.util.Arrays.fill(out, Taint.of(Set.copyOf(relevant), true));
                return out;
            }
            for (int i = 0; i < labels.length; i++) {
                var column = placed.get(i);
                out[i] = column.byLabel() && labels[i] != null
                        ? column.taint().plus(namedLike(labels[i]))
                        : column.taint();
            }
            return out;
        }

        /**
         * The masks carried by an output name, looked up by the label the server returned for it.
         * A server may hand a name back changed: MySQL drops leading spaces, PostgreSQL cuts it at
         * 63 bytes. So surrounding whitespace is ignored, and a label long enough to have been cut
         * also answers for every name it begins.
         */
        private Taint namedLike(String label) {
            var wanted = key(label).strip();
            boolean mayBeCut = wanted.getBytes(StandardCharsets.UTF_8).length >= SHORTEST_NAME_LIMIT;
            var found = Taint.NONE;
            for (var entry : names.entrySet()) {
                var name = entry.getKey().strip();
                if (name.equals(wanted)) {
                    found = found.plus(entry.getValue());
                } else if (mayBeCut && name.startsWith(wanted)) {
                    found = found.plus(entry.getValue().asDerived());
                }
            }
            return found;
        }

        // ---- shapes -----------------------------------------------------------------------------

        private Shape shapeOf(Select body) {
            declare(body.getWithItemsList());
            if (body.getPivot() != null || body.getUnPivot() != null
                    || body.getMySqlProcedureAnalyse() != null) {
                return new Opaque();
            }
            return switch (body) {
                case PlainSelect plain -> plainShape(plain);
                case SetOperationList list -> {
                    var branches = new ArrayList<Shape>();
                    for (Select branch : list.getSelects()) {
                        branches.add(shapeOf(branch));
                    }
                    yield new Union(branches);
                }
                case ParenthesedSelect parenthesed -> shapeOf(parenthesed.getSelect());
                // A list of constants has no column to mask; one that reads a table is not followed.
                case Values values -> readsNothing(SqlStatementInspector.inspectExpression(values))
                        ? new Plain(List.of(new Star(Taint.NONE)))
                        : new Opaque();
                case TableStatement table -> new Plain(List.of(new Star(tableTaint(table.getTable()))));
                default -> new Opaque();
            };
        }

        private void declare(List<WithItem<?>> withItems) {
            if (withItems == null) {
                return;
            }
            for (WithItem<?> item : withItems) {
                if (!(item.getStatement() instanceof ParenthesedSelect body)) {
                    // A data-modifying WITH item is refused at submission.
                    spill.addAll(relevant);
                    continue;
                }
                var columnNames = new ArrayList<String>();
                if (item.getWithItemList() != null) {
                    for (SelectItem<?> column : item.getWithItemList()) {
                        columnNames.add(key(column.getExpression().toString()));
                    }
                }
                var name = item.getAlias() == null ? null : key(item.getAlias().getName());
                var source = export(body, name, columnNames);
                if (name != null && !java.util.Objects.equals(withBodies.get(name), source.slots())) {
                    withBodies.put(name, source.slots());
                    changed = true;
                }
            }
        }

        private Shape plainShape(PlainSelect plain) {
            var sources = new ArrayList<Source>();
            boolean decidable = scanFrom(plain.getFromItem(), sources);
            if (plain.getJoins() != null) {
                for (Join join : plain.getJoins()) {
                    decidable &= scanFrom(join.getFromItem(), sources);
                }
            }
            if (!decidable || plain.getSelectItems() == null
                    || (plain.getLateralViews() != null && !plain.getLateralViews().isEmpty())) {
                return new Opaque();
            }
            // FOR JSON / FOR XML folds the rows into one value: nothing in it is a column's own.
            boolean folded = plain.getForClause() != null || plain.getForXmlPath() != null;
            var slots = new ArrayList<Slot>();
            for (SelectItem<?> item : plain.getSelectItems()) {
                Expression expression = item.getExpression();
                if (expression instanceof AllColumns star) {
                    if (star.getReplaceExpressions() != null
                            && !star.getReplaceExpressions().isEmpty()) {
                        return new Opaque();
                    }
                    var expanded = expand(item, plain, sources);
                    if (expanded != null) {
                        slots.addAll(expanded);
                    } else {
                        slots.add(new Star(starTaint(item, sources)));
                    }
                } else {
                    slots.add(new Fixed(outputName(item),
                            itemTaint(item, expression instanceof Column && !folded)));
                }
            }
            return new Plain(slots);
        }

        /**
         * Registers what one FROM item hands to the select that reads it.
         *
         * @return {@code false} when the item reshapes its rows so that the select's output can no
         *     longer be matched to its select list
         */
        private boolean scanFrom(FromItem item, List<Source> sources) {
            if (item == null) {
                return true;
            }
            if (item.getPivot() != null || item.getUnPivot() != null) {
                return false;
            }
            var alias = item.getAlias();
            var aliasName = alias == null || alias.getName() == null ? null : key(alias.getName());
            rowName(aliasName);
            switch (item) {
                case Table table -> {
                    rowName(key(table.getName()));
                    // An unqualified name may be a WITH item; a real table of that name is told
                    // apart where it matters, by the references the inspector resolved.
                    var name = table.getSchemaName() == null ? key(table.getName()) : null;
                    boolean known = name != null
                            && (names.containsKey(name) || withBodies.containsKey(name));
                    if (hasColumnList(alias) && (known || masked(table))) {
                        // users AS u(a, b) renames by position: a name no longer says which column.
                        spill.addAll(relevant);
                    }
                    if (known) {
                        var carried = names.getOrDefault(name, Taint.NONE);
                        sources.add(new Source(aliasName != null ? aliasName : name,
                                withBodies.get(name), carried));
                        taintName(aliasName, carried.asDerived());
                    }
                }
                case ParenthesedFromItem group -> {
                    if ((group.getJoins() == null || group.getJoins().isEmpty())
                            && group.getFromItem() instanceof Select only) {
                        // (VALUES (1), (2)) AS v(id) — a derived table in parentheses.
                        sources.add(export(only, aliasName, columnList(alias)));
                        return true;
                    }
                    if (hasColumnList(alias)) {
                        spill.addAll(relevant);
                    }
                    boolean decidable = scanFrom(group.getFromItem(), sources);
                    if (group.getJoins() != null) {
                        for (Join join : group.getJoins()) {
                            decidable &= scanFrom(join.getFromItem(), sources);
                        }
                    }
                    return decidable;
                }
                case Select select -> sources.add(export(select, aliasName, columnList(alias)));
                case TableFunction function -> {
                    // Its output names are the function's own, so it is not followed: clean when
                    // fed constants or unmasked columns (generate_series(1, 10), unnest(u.tags)),
                    // undecidable when fed a masked column, a whole row or a query.
                    var functions = function.getFunctions();
                    if (functions == null || !functions.stream()
                            .allMatch(fed -> readsNothingMasked(SqlStatementInspector.inspectExpression(fed)))) {
                        spill.addAll(relevant);
                    }
                }
                default -> spill.addAll(relevant);
            }
            return true;
        }

        /**
         * Hands a derived table's or WITH item's masks on under its output names, its alias and
         * its positional column list.
         */
        private Source export(Select body, String alias, List<String> columnNames) {
            var slots = flatten(shapeOf(body));
            if (slots == null) {
                spill.addAll(relevant);
                return new Source(alias, null, Taint.NONE);
            }
            var all = Taint.NONE;
            boolean positional = columnNames.size() == slots.size();
            for (Slot slot : slots) {
                all = all.plus(slot.taint());
                positional &= slot instanceof Fixed;
            }
            if (alias != null) {
                taintName(alias, all.asDerived());
            }
            for (int i = 0; i < columnNames.size(); i++) {
                taintName(columnNames.get(i), positional ? slots.get(i).taint() : all.asDerived());
            }
            for (Slot slot : slots) {
                if (slot instanceof Fixed fixed && !fixed.taint().isEmpty()) {
                    if (fixed.name() != null) {
                        taintName(fixed.name(), fixed.taint());
                    } else if (!positional) {
                        // A computed output nobody named: the engine names it, each its own way.
                        spill.addAll(fixed.taint().masks());
                    }
                }
            }
            if (columnNames.isEmpty()) {
                return new Source(alias, slots, all);
            }
            if (!positional) {
                // A partial or unmatched column list: which output took which name is not known.
                return new Source(alias, null, all);
            }
            var renamed = new ArrayList<Slot>();
            for (int i = 0; i < slots.size(); i++) {
                renamed.add(new Fixed(columnNames.get(i), slots.get(i).taint()));
            }
            return new Source(alias, renamed, all);
        }

        /**
         * The slots a {@code *} or {@code d.*} stands for when it reads one derived table or WITH
         * item whose own outputs are known, so its columns are placed rather than read by label;
         * {@code null} when it reads a real table or more than one item.
         */
        private List<Slot> expand(SelectItem<?> item, PlainSelect plain, List<Source> sources) {
            var facts = items.get(item);
            if (facts == null || !facts.references().isEmpty()) {
                return null;
            }
            Source only = null;
            if (item.getExpression() instanceof AllTableColumns qualified) {
                var name = key(qualified.getTable().getName());
                for (Source source : sources) {
                    if (name.equals(source.name())) {
                        if (only != null) {
                            return null;
                        }
                        only = source;
                    }
                }
            } else if (sources.size() == 1 && !(plain.getFromItem() instanceof ParenthesedFromItem)
                    && (plain.getJoins() == null || plain.getJoins().isEmpty())) {
                only = sources.get(0);
            }
            return only == null ? null : only.slots();
        }

        /**
         * A derived body as one list of slots, or {@code null} when it cannot be lined up. A set
         * operation is matched by position; one that selects {@code *} is not lined up at all.
         */
        private List<Slot> flatten(Shape shape) {
            return switch (shape) {
                case Opaque ignored -> null;
                case Plain plain -> plain.slots();
                case Union union -> flattenUnion(union);
            };
        }

        private List<Slot> flattenUnion(Union union) {
            List<Slot> first = null;
            var merged = new ArrayList<Taint>();
            boolean aligned = true;
            var all = Taint.NONE;
            for (Shape branch : union.branches()) {
                var slots = flatten(branch);
                if (slots == null) {
                    return null;
                }
                if (first == null) {
                    first = slots;
                }
                aligned &= slots.size() == first.size();
                for (int i = 0; i < slots.size(); i++) {
                    var slot = slots.get(i);
                    aligned &= slot instanceof Fixed;
                    all = all.plus(slot.taint());
                    if (i < merged.size()) {
                        merged.set(i, merged.get(i).plus(slot.taint()));
                    } else {
                        merged.add(slot.taint());
                    }
                }
            }
            if (first == null || all.isEmpty()) {
                return first;
            }
            if (!aligned) {
                return null;
            }
            var out = new ArrayList<Slot>();
            for (int i = 0; i < first.size(); i++) {
                out.add(new Fixed(((Fixed) first.get(i)).name(), merged.get(i)));
            }
            return out;
        }

        // ---- taints -----------------------------------------------------------------------------

        private Taint itemTaint(SelectItem<?> item, boolean bareColumn) {
            var facts = items.get(item);
            if (facts == null) {
                return Taint.of(Set.copyOf(relevant), true);
            }
            var masks = new LinkedHashSet<MaskRef>();
            boolean derived = !bareColumn;
            for (ColumnReference reference : facts.references()) {
                for (MaskRef mask : relevant) {
                    if (reads(reference, mask)) {
                        masks.add(mask);
                        derived |= reference.isWildcard();
                    }
                }
            }
            for (String name : facts.looseNames()) {
                var carried = names.get(name);
                if (carried != null) {
                    masks.addAll(carried.masks());
                    derived |= carried.derived();
                }
            }
            return Taint.of(masks, derived);
        }

        /** What a {@code *} or {@code t.*} can return; its real columns keep their own names. */
        private Taint starTaint(SelectItem<?> item, List<Source> sources) {
            var facts = items.get(item);
            if (facts == null) {
                return Taint.of(Set.copyOf(relevant), true);
            }
            var masks = new LinkedHashSet<MaskRef>();
            for (ColumnReference reference : facts.references()) {
                for (MaskRef mask : relevant) {
                    if (reads(reference, mask)) {
                        masks.add(mask);
                        taintName(mask.keys().bare(), new Taint(Set.of(mask), false));
                    }
                }
            }
            if (item.getExpression() instanceof AllTableColumns) {
                for (String name : facts.looseNames()) {
                    var carried = names.get(name);
                    if (carried != null) {
                        masks.addAll(carried.masks());
                    }
                }
            } else {
                for (Source source : sources) {
                    masks.addAll(source.all().masks());
                }
            }
            return Taint.of(masks, true);
        }

        private Taint tableTaint(Table table) {
            var masks = new LinkedHashSet<MaskRef>();
            var name = key(table.getFullyQualifiedName());
            for (MaskRef mask : relevant) {
                if (mask.keys().coversTable(name)) {
                    masks.add(mask);
                    taintName(mask.keys().bare(), new Taint(Set.of(mask), false));
                }
            }
            var carried = names.get(name);
            if (carried != null) {
                masks.addAll(carried.masks());
            }
            return Taint.of(masks, true);
        }

        private static boolean readsNothing(SqlStatementInspector.Inspection inspection) {
            return inspection.tables().isEmpty() && inspection.columns().isEmpty();
        }

        /** Walked outside any scope, so decided by name: no masked or tracked name, no whole row. */
        private boolean readsNothingMasked(SqlStatementInspector.Inspection inspection) {
            if (!inspection.selectItems().isEmpty()) {
                return false;
            }
            for (ColumnReference reference : inspection.columns()) {
                var name = reference.column();
                if (reference.isWildcard() || names.containsKey(name) || rowNames.contains(name)) {
                    return false;
                }
                for (MaskRef mask : relevant) {
                    if (mask.keys().bare().equals(name)) {
                        return false;
                    }
                }
            }
            return true;
        }

        private boolean masked(Table table) {
            var name = key(table.getFullyQualifiedName());
            for (MaskRef mask : relevant) {
                if (mask.keys().coversTable(name)) {
                    return true;
                }
            }
            return false;
        }

        private void rowName(String name) {
            if (name != null && !name.isBlank() && rowNames.add(name)) {
                changed = true;
            }
        }

        private static boolean reads(ColumnReference reference, MaskRef mask) {
            if (!reference.isWildcard() && !mask.keys().bare().equals(reference.column())) {
                return false;
            }
            return coversAny(mask, reference.candidateTables());
        }

        private void taintName(String name, Taint taint) {
            if (name == null || name.isBlank() || taint.isEmpty()) {
                return;
            }
            var before = names.get(name);
            var after = before == null ? taint : before.plus(taint);
            if (!after.equals(before)) {
                names.put(name, after);
                changed = true;
            }
        }

        // ---- placement --------------------------------------------------------------------------

        /**
         * One result column. {@code byLabel} marks a column a {@code *} of the label-defining
         * select expanded to: its name is a real output name, so it is looked up among the tainted
         * names. {@code star} is what that {@code *} could return, which is what the column
         * carries when the select is a later set-operation branch and so does not name it.
         */
        private record Placed(Taint taint, boolean byLabel, Taint star) {

            Taint asLaterBranch() {
                return byLabel ? taint.plus(star) : taint;
            }
        }

        /**
         * Lines the top-level shape up with the result's columns, or returns {@code null} when the
         * select list and the result cannot be matched.
         */
        private List<Placed> place(Shape shape, int columnCount) {
            return switch (shape) {
                case Opaque ignored -> null;
                case Plain plain -> placePlain(plain.slots(), columnCount);
                case Union union -> placeUnion(union, columnCount);
            };
        }

        private List<Placed> placeUnion(Union union, int columnCount) {
            List<Placed> out = null;
            for (Shape branch : union.branches()) {
                var placed = place(branch, columnCount);
                if (placed == null) {
                    return null;
                }
                if (out == null) {
                    out = new ArrayList<>(placed);
                    continue;
                }
                for (int i = 0; i < columnCount; i++) {
                    var mine = out.get(i);
                    out.set(i, new Placed(mine.taint().plus(placed.get(i).asLaterBranch()),
                            mine.byLabel(), mine.star()));
                }
            }
            return out;
        }

        private static List<Placed> placePlain(List<Slot> slots, int columnCount) {
            int firstStar = -1;
            int lastStar = -1;
            for (int i = 0; i < slots.size(); i++) {
                if (slots.get(i) instanceof Star) {
                    firstStar = firstStar < 0 ? i : firstStar;
                    lastStar = i;
                }
            }
            var out = new ArrayList<Placed>(columnCount);
            if (firstStar < 0) {
                if (slots.size() != columnCount) {
                    return null;
                }
                slots.forEach(slot -> out.add(new Placed(slot.taint(), false, Taint.NONE)));
                return out;
            }
            int trailing = slots.size() - 1 - lastStar;
            if (firstStar + trailing > columnCount) {
                return null;
            }
            var stars = Taint.NONE;
            for (int i = firstStar; i <= lastStar; i++) {
                var slot = slots.get(i);
                if (slot instanceof Fixed && !slot.taint().isEmpty()) {
                    // Between two stars: its position cannot be known.
                    return null;
                }
                stars = stars.plus(slot.taint());
            }
            for (int i = 0; i < columnCount; i++) {
                if (i < firstStar) {
                    out.add(new Placed(slots.get(i).taint(), false, Taint.NONE));
                } else if (i >= columnCount - trailing) {
                    out.add(new Placed(slots.get(slots.size() - (columnCount - i)).taint(), false,
                            Taint.NONE));
                } else {
                    out.add(new Placed(Taint.NONE, true, stars));
                }
            }
            return out;
        }

        // ---- names ------------------------------------------------------------------------------

        private static String outputName(SelectItem<?> item) {
            if (item.getAlias() != null && item.getAlias().getName() != null) {
                return key(item.getAlias().getName());
            }
            return item.getExpression() instanceof Column column ? key(column.getColumnName()) : null;
        }

        private static boolean hasColumnList(Alias alias) {
            return alias != null && alias.getAliasColumns() != null
                    && !alias.getAliasColumns().isEmpty();
        }

        private static List<String> columnList(Alias alias) {
            var out = new ArrayList<String>();
            if (hasColumnList(alias)) {
                for (Alias.AliasColumn column : alias.getAliasColumns()) {
                    out.add(key(column.name));
                }
            }
            return out;
        }

        private static String key(String identifier) {
            return SqlParserServiceImpl.normalizeIdentifier(identifier);
        }
    }
}
