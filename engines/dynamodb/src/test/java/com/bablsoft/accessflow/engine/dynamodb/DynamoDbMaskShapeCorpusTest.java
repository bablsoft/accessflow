package com.bablsoft.accessflow.engine.dynamodb;

import com.bablsoft.accessflow.core.api.ColumnMaskDirective;
import com.bablsoft.accessflow.core.api.MaskingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A corpus of {@code SELECT} shapes over a table with masked attributes, run through the same
 * parse → {@link DynamoDbMaskScan} sequence as {@link DynamoDbQueryExecutor}. Every shape is pinned
 * to what the scan decides: nothing, the whole result, or — per returned key — untouched, the
 * policy's own strategy, {@code ***}, or a mask inside the value.
 *
 * <p>The fixture masks {@code Users.ssn} and the nested {@code Users.contact.phone} with PARTIAL
 * policies and restricts {@code Users.profile} (a map) and {@code tags} (a list). {@code Accounts}
 * carries no mask of its own, but the same paths are masked there too — as the attributes' own
 * names always were, the mapper never having asked which table a ref names.
 * The same corpus runs against {@code amazon/dynamodb-local} in
 * {@code DynamoDbMaskShapeCorpusIntegrationTest}, where no cell of any result may hold a masked
 * value raw; {@link Live} pins what the server did with each shape.
 */
class DynamoDbMaskShapeCorpusTest {

    static final UUID SSN_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    static final UUID PHONE_POLICY = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    static final Map<String, String> PARTIAL_PARAMS = Map.of("visible_suffix", "4");
    static final List<ColumnMaskDirective> MASKS = List.of(
            new ColumnMaskDirective("Users.ssn", MaskingStrategy.PARTIAL, PARTIAL_PARAMS, SSN_POLICY),
            new ColumnMaskDirective("Users.contact.phone", MaskingStrategy.PARTIAL, PARTIAL_PARAMS,
                    PHONE_POLICY));
    static final List<String> RESTRICTED = List.of("Users.profile", "tags");

    /** The scan decides nothing: the statement reads no masked attribute by a path of its own. */
    static final String NONE = "-";
    /** Every returned attribute is {@code ***}. */
    static final String ALL = "ALL";

    private static final PartiQlQueryParser PARSER = new PartiQlQueryParser(TestMessages.keyEcho());

    /** What {@code amazon/dynamodb-local:2.5.2} did with the shape. */
    enum Live { RUNS, SERVER_REJECTS }

    /**
     * @param expect {@link #NONE}, {@link #ALL}, or {@code key:code} for every plain path of the
     *               select list, sorted by key: {@code .} untouched, {@code S} the policy's
     *               strategy on the whole value, {@code F} {@code ***}, {@code P} a mask inside
     */
    record Shape(String label, String sql, String expect, Live live) {

        @Override
        public String toString() {
            return label;
        }
    }

    // ---- the tests ------------------------------------------------------------------------------

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("corpus")
    void aShapeIsMaskedAsPinned(Shape shape) {
        assertThat(verdict(shape.sql())).as(shape.sql()).isEqualTo(shape.expect());
    }

    @Test
    void theCorpusHoldsDistinctShapes() {
        assertThat(corpus()).extracting(Shape::label).doesNotHaveDuplicates();
        assertThat(corpus()).extracting(Shape::sql).doesNotHaveDuplicates();
        assertThat(corpus()).hasSizeGreaterThanOrEqualTo(60);
    }

    static DynamoDbMaskScan.Plan plan(String sql) {
        return DynamoDbMaskScan.scan(PARSER.parseStatement(sql), RESTRICTED, MASKS);
    }

    static String verdict(String sql) {
        var plan = plan(sql);
        if (plan.isNone()) {
            return NONE;
        }
        if (plan.maskAll()) {
            return ALL;
        }
        var verdict = new ArrayList<String>();
        new TreeMap<>(plan.byKey()).forEach((key, target) -> verdict.add(key + ":" + code(target)));
        return String.join(" ", verdict);
    }

    static char code(DynamoDbMaskScan.Target target) {
        if (target.whole() != null) {
            return target.whole().strategy() == MaskingStrategy.FULL ? 'F' : 'S';
        }
        return target.paths().isEmpty() ? '.' : 'P';
    }

    // ---- the corpus -----------------------------------------------------------------------------

    static List<Shape> corpus() {
        var shapes = new ArrayList<Shape>();
        shapes.addAll(topLevelAttributes());
        shapes.addAll(nestedPaths());
        shapes.addAll(indexedPaths());
        shapes.addAll(notAPath());
        shapes.addAll(clausesBehindTheSelectList());
        shapes.addAll(commentsAndSpelling());
        return shapes;
    }

    private static List<Shape> topLevelAttributes() {
        return List.of(
                runs("star", "SELECT * FROM Users", NONE),
                runs("no masked attribute", "SELECT id, name FROM Users", NONE),
                runs("the attribute", "SELECT ssn FROM Users", "ssn:S"),
                runs("the attribute beside another", "SELECT id, ssn FROM Users", "id:. ssn:S"),
                runs("quoted attribute", "SELECT \"ssn\" FROM Users", "ssn:S"),
                runs("quoted table", "SELECT ssn FROM \"Users\"", "ssn:S"),
                runs("restricted map", "SELECT profile FROM Users", "profile:F"),
                runs("restricted list", "SELECT tags FROM Users", "tags:F"),
                runs("a map holding a masked attribute", "SELECT contact FROM Users", "contact:P"),
                runs("a map holding one, beside others",
                        "SELECT id, contact, name FROM Users", "contact:P id:. name:."),
                runs("ALL", "SELECT ALL ssn FROM Users", "ssn:S"),
                runs("ALL, star", "SELECT ALL * FROM Users", NONE),
                rejected("DISTINCT", "SELECT DISTINCT ssn FROM Users", "ssn:S"),
                runs("another table, same attribute name", "SELECT id, ssn FROM Accounts",
                        "id:. ssn:S"),
                runs("another table, a list restricted everywhere",
                        "SELECT id, tags FROM Accounts", "id:. tags:F"));
    }

    private static List<Shape> nestedPaths() {
        return List.of(
                runs("below a restricted map", "SELECT profile.ssn FROM Users", "ssn:F"),
                runs("below a restricted map, another name", "SELECT profile.city FROM Users",
                        "city:F"),
                runs("two levels below", "SELECT profile.deep.ssn FROM Users", "ssn:F"),
                runs("a map below", "SELECT profile.deep FROM Users", "deep:F"),
                runs("quoted steps", "SELECT \"profile\".\"ssn\" FROM Users", "ssn:F"),
                runs("one quoted step", "SELECT profile.\"city\" FROM Users", "city:F"),
                runs("bracket step", "SELECT profile['ssn'] FROM Users", "ssn:F"),
                runs("bracket steps", "SELECT profile['deep']['ok'] FROM Users", "ok:F"),
                runs("the exact path of a nested mask", "SELECT contact.phone FROM Users",
                        "phone:S"),
                runs("a sibling of a nested mask", "SELECT contact.email FROM Users", NONE),
                runs("a nested mask and its sibling",
                        "SELECT contact.email, contact.phone FROM Users", "email:. phone:S"),
                runs("below a restricted map, beside plain attributes",
                        "SELECT id, profile.city, name FROM Users", "city:F id:. name:."),
                runs("two masked paths", "SELECT profile.deep.ok, contact.phone, id FROM Users",
                        "id:. ok:F phone:S"),
                runs("the table as the first step", "SELECT Users.ssn FROM Users", "ssn:S"),
                runs("another table, same path", "SELECT profile.city FROM Accounts", "city:F"),
                runs("another table, same nested path", "SELECT contact.phone FROM Accounts",
                        "phone:S"),
                runs("another table, a map holding the nested path",
                        "SELECT contact FROM Accounts", "contact:P"),
                runs("another table, no masked path", "SELECT id, note FROM Accounts", NONE),
                rejected("the attribute and a path returning under its name",
                        "SELECT ssn, profile.ssn FROM Users", ALL),
                rejected("a plain attribute and a masked path under its name",
                        "SELECT name, profile.name FROM Users", ALL),
                rejected("a map and a path into it", "SELECT profile, profile.ssn FROM Users",
                        "profile:F ssn:F"));
    }

    private static List<Shape> indexedPaths() {
        return List.of(
                runs("an element of a restricted list", "SELECT tags[0] FROM Users", ALL),
                runs("a path into an element", "SELECT tags[1].ssn FROM Users", ALL),
                runs("an element beside a plain attribute", "SELECT id, tags[0] FROM Users", ALL),
                runs("an element below a restricted map", "SELECT profile.pets[0] FROM Users", ALL),
                runs("a bracket step, then an index", "SELECT profile['pets'][1] FROM Users", ALL),
                runs("an element of an unmasked list", "SELECT scores[0] FROM Users", NONE),
                runs("an unmasked element beside the attribute",
                        "SELECT scores[0], ssn FROM Users", "ssn:S"),
                runs("an unmasked element beside plain attributes",
                        "SELECT scores[1], id FROM Users", NONE));
    }

    private static List<Shape> notAPath() {
        return List.of(
                rejected("alias", "SELECT ssn AS x FROM Users", ALL),
                rejected("alias without AS", "SELECT ssn x FROM Users", ALL),
                rejected("function", "SELECT size(ssn) FROM Users", ALL),
                rejected("function over a path", "SELECT upper(profile.ssn) FROM Users", ALL),
                rejected("concatenation", "SELECT ssn || 'x' FROM Users", ALL),
                rejected("arithmetic", "SELECT id, ssn + 1 FROM Users", ALL),
                rejected("VALUE", "SELECT VALUE ssn FROM Users", ALL),
                rejected("list constructor", "SELECT [ssn] FROM Users", ALL),
                rejected("struct constructor", "SELECT {'a': ssn} FROM Users", ALL),
                rejected("a string for a path", "SELECT ['ssn'] FROM Users", ALL),
                rejected("CASE", "SELECT CASE WHEN id = 'u1' THEN ssn END FROM Users", ALL),
                rejected("path wildcard", "SELECT profile.* FROM Users", ALL),
                rejected("star, then the attribute", "SELECT *, ssn FROM Users", ALL),
                rejected("an attribute, then star", "SELECT id, * FROM Users", ALL),
                rejected("the attribute twice", "SELECT ssn, ssn FROM Users", ALL),
                runs("parenthesised", "SELECT (ssn) FROM Users", ALL),
                runs("parenthesised path", "SELECT (profile.city) FROM Users", ALL),
                runs("parenthesised first step", "SELECT (profile).ssn FROM Users", ALL),
                runs("parenthesised, beside a plain attribute", "SELECT id, (ssn) FROM Users", ALL),
                runs("parenthesised, unmasked", "SELECT ((name)) FROM Users", NONE),
                runs("parenthesised and unmasked, beside the attribute",
                        "SELECT (name), ssn FROM Users", "ssn:S"),
                rejected("count", "SELECT COUNT(*) FROM Users", NONE),
                rejected("function over an unmasked attribute", "SELECT size(name) FROM Users",
                        NONE));
    }

    private static List<Shape> clausesBehindTheSelectList() {
        return List.of(
                runs("WHERE on the attribute",
                        "SELECT id, name FROM Users WHERE ssn = '123-45-6789'", NONE),
                runs("WHERE on a masked path",
                        "SELECT id FROM Users WHERE profile.ssn = 'NESTED-SECRET-1'", NONE),
                runs("WHERE with a function over the attribute",
                        "SELECT id FROM Users WHERE contains(ssn, '45')", NONE),
                runs("WHERE on the attribute, attribute selected",
                        "SELECT ssn FROM Users WHERE begins_with(ssn, '123')", "ssn:S"),
                runs("WHERE on the key, path selected",
                        "SELECT profile.city FROM Users WHERE id = 'u1'", "city:F"),
                runs("ORDER BY", "SELECT id, name FROM Users WHERE id = 'u1' ORDER BY id", NONE),
                runs("ORDER BY, attribute selected",
                        "SELECT id, ssn FROM Users WHERE id = 'u1' ORDER BY id DESC", "id:. ssn:S"));
    }

    private static List<Shape> commentsAndSpelling() {
        return List.of(
                runs("a comment naming the attribute", "SELECT id /* ssn */, name FROM Users", NONE),
                runs("a comment inside a path", "SELECT profile /* x */ . /* y */ city FROM Users",
                        "city:F"),
                runs("a line comment", "SELECT ssn -- , id\n FROM Users", "ssn:S"),
                runs("line breaks and tabs", "SELECT\n\tprofile.ssn\nFROM\n\tUsers", "ssn:F"),
                runs("spaces inside a path", "SELECT profile . city , id FROM Users", "city:F id:."),
                runs("spaces inside brackets", "SELECT profile [ 'ssn' ] FROM Users", "ssn:F"),
                runs("lower-case keywords", "select ssn from Users", "ssn:S"),
                runs("another case of the attribute", "SELECT SSN FROM Users", "SSN:S"),
                runs("another case of a path", "SELECT Profile.City FROM Users", "City:F"),
                runs("trailing semicolon", "SELECT contact.phone FROM Users;", "phone:S"));
    }

    private static Shape runs(String label, String sql, String expect) {
        return new Shape(label, sql, expect, Live.RUNS);
    }

    private static Shape rejected(String label, String sql, String expect) {
        return new Shape(label, sql, expect, Live.SERVER_REJECTS);
    }
}
