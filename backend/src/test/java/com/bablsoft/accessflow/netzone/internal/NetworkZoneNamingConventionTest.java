package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.CreateDatasourceCommand;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.UpdateDatasourceCommand;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRules.Rule;
import org.junit.jupiter.api.Test;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The guard finds what a call touches by name. A {@code UUID} in a checked method's arguments or
 * result, at any depth the guard walks (records, collections, optionals, maps), must either be a
 * name the guard reads or one the rule table ignores for that interface, so a new
 * {@code targetDatasourceId} or {@code List<UUID>} fails the build instead of passing unseen.
 */
class NetworkZoneNamingConventionTest {

    @Test
    void everyIdInACheckedArgumentIsReadOrIgnored() {
        var unknown = new ArrayList<String>();
        forEachChecked((type, method) -> unknown.addAll(scan(type, method).unknownInArguments));
        assertThat(unknown).as("argument ids neither read by the guard nor ignored in NetworkZoneRules").isEmpty();
    }

    @Test
    void everyIdInACheckedResultIsReadOrIgnored() {
        var unknown = new ArrayList<String>();
        forEachChecked((type, method) -> unknown.addAll(scan(type, method).unknownInResult));
        assertThat(unknown).as("result ids neither read by the guard nor ignored in NetworkZoneRules").isEmpty();
    }

    /** A checked method the guard cannot tie to any datasource is not checked at all. */
    @Test
    void everyCheckedMethodYieldsAReference() {
        var blind = new ArrayList<String>();
        forEachChecked((type, method) -> {
            if (!scan(type, method).yieldsReference()) {
                blind.add(type.getSimpleName() + "." + method.getName());
            }
        });
        assertThat(blind).as("checked methods with no readable reference in arguments or result").isEmpty();
    }

    /**
     * Results are filtered by what their records name, so a checked method must return records
     * (or containers of them), plain values, or nothing; any other class would pass unread.
     */
    @Test
    void everyCheckedResultIsSomethingTheGuardCanRead() {
        var unreadable = new ArrayList<String>();
        forEachChecked((type, method) -> {
            if (!readable(method.getGenericReturnType())) {
                unreadable.add(type.getSimpleName() + "." + method.getName() + " -> " + method.getGenericReturnType());
            }
        });
        assertThat(unreadable).isEmpty();
    }

    /** The guard finds the reviewer queue's datasource set, and builds the long call, by name. */
    @Test
    void reviewerQueueOverloadsLineUp() {
        var overloads = Arrays.stream(QueryRequestLookupService.class.getMethods())
                .filter(m -> m.getName().equals("findPendingForReviewer")).toList();
        var full = overloads.stream().filter(m -> NetworkZoneRules.rule(QueryRequestLookupService.class, m)
                == Rule.PENDING_FOR_REVIEWER).findFirst().orElseThrow();
        var shortForm = overloads.stream().filter(m -> NetworkZoneRules.rule(QueryRequestLookupService.class, m)
                == Rule.PENDING_FOR_REVIEWER_SHORT).findFirst().orElseThrow();

        int index = NetworkZoneGuard.datasourceIdsIndex(full);
        assertThat(full.getParameterTypes()[index]).isEqualTo(Set.class);
        var expected = new ArrayList<>(Arrays.asList(full.getParameterTypes()));
        expected.remove(index);
        assertThat(shortForm.getParameterTypes()).containsExactlyElementsOf(expected);
    }

    // The checks above fail on each shape the issue names.

    @Test
    void anUnknownIdInAResultRecordIsReported() throws Exception {
        var result = scan(Shapes.class, Shapes.class.getMethod("target"));
        assertThat(result.unknownInResult).containsExactly("Shapes.target -> .targetDatasourceId");
        assertThat(result.yieldsReference()).isFalse();
    }

    @Test
    void anUnknownIdCollectionOrMapIsReported() throws Exception {
        assertThat(scan(Shapes.class, Shapes.class.getMethod("ids", List.class)).unknownInArguments)
                .containsExactly("Shapes.ids(datasourceIds)<>");
        assertThat(scan(Shapes.class, Shapes.class.getMethod("keyed", Map.class)).unknownInArguments)
                .containsExactly("Shapes.keyed(byId)<>");
        assertThat(scan(Shapes.class, Shapes.class.getMethod("holder", Holder.class)).unknownInArguments)
                .containsExactly("Shapes.holder(holder).byName<>.otherDatasourceId");
    }

    @Test
    void anIdReadThroughAMapOrPageCounts() throws Exception {
        var holder = scan(Shapes.class, Shapes.class.getMethod("holder", Holder.class));
        assertThat(holder.argumentsYield).isTrue();
        var page = scan(Shapes.class, Shapes.class.getMethod("page", PageRequest.class));
        assertThat(page.unknownInResult).isEmpty();
        assertThat(page.resultYields).isTrue();
    }

    @Test
    void aBareIdWithNoEntryIsReportedAndYieldsNothing() throws Exception {
        var result = scan(Shapes.class, Shapes.class.getMethod("foo", UUID.class));
        assertThat(result.unknownInArguments).containsExactly("Shapes.foo(id)");
        assertThat(result.yieldsReference()).isFalse();
    }

    @Test
    void anArrayOfIdsIsReported() throws Exception {
        assertThat(scan(Shapes.class, Shapes.class.getMethod("array", UUID[].class)).unknownInArguments)
                .containsExactly("Shapes.array(datasourceId)[] is not read");
    }

    @Test
    void aMapResultIsNotSomethingTheGuardCanFilter() throws Exception {
        assertThat(readable(Shapes.class.getMethod("mapped").getGenericReturnType())).isFalse();
    }

    @Test
    void typesTheTestCannotResolveFailClosed() throws Exception {
        assertThat(scan(Shapes.class, Shapes.class.getMethod("anything", Object.class)).unknownInArguments)
                .containsExactly("Shapes.anything(value) cannot be checked: java.lang.Object");
        assertThat(scan(Shapes.class, Shapes.class.getMethod("wild", List.class)).unknownInArguments)
                .containsExactly("Shapes.wild(rows)<> cannot be checked: ? extends "
                        + Row.class.getTypeName());
        assertThat(scan(Shapes.class, Shapes.class.getMethod("generic")).unknownInResult)
                .containsExactly("Shapes.generic ->  cannot be checked: T");
        assertThat(scan(Shapes.class, Shapes.class.getMethod("sealed", Node.class)).unknownInArguments)
                .containsExactly("Shapes.sealed(node) cannot be checked: " + Node.class.getTypeName());
    }

    @Test
    void anIdDeeperThanTheGuardReadsIsReported() throws Exception {
        var deep = scan(Shapes.class, Shapes.class.getMethod("deep", List.class));
        assertThat(deep.unknownInArguments).singleElement().asString().contains("is deeper than the guard reads");
        assertThat(deep.argumentsYield).isFalse();
    }

    @Test
    void environmentsAndDatasourceRecordsYieldReferences() throws Exception {
        assertThat(scan(Shapes.class, Shapes.class.getMethod("create", CreateDatasourceCommand.class))
                .yieldsReference()).isTrue();
        assertThat(scan(Shapes.class, Shapes.class.getMethod("move", Moved.class)).yieldsReference()).isTrue();
        assertThat(scan(Shapes.class, Shapes.class.getMethod("refs")).yieldsReference()).isTrue();
        assertThat(scan(Shapes.class, Shapes.class.getMethod("nothing", String.class)).yieldsReference()).isFalse();
    }

    @SuppressWarnings("unused")
    interface Shapes {
        Target target();

        void ids(List<UUID> datasourceIds);

        void keyed(Map<UUID, String> byId);

        void holder(Holder holder);

        PageResponse<Row> page(PageRequest pageRequest);

        void foo(UUID id);

        void array(UUID[] datasourceId);

        void create(CreateDatasourceCommand command);

        void move(Moved moved);

        List<DatasourceRef> refs();

        String nothing(String value);

        Map<String, DatasourceRef> mapped();

        void anything(Object value);

        void wild(List<? extends Row> rows);

        <T> T generic();

        void sealed(Node node);

        void deep(List<List<List<List<List<List<Row>>>>>> rows);
    }

    sealed interface Node permits Leaf {
    }

    record Leaf(UUID datasourceId) implements Node {
    }

    record Target(UUID targetDatasourceId) {
    }

    record Holder(Map<String, Inner> byName) {
    }

    record Inner(UUID datasourceId, UUID otherDatasourceId) {
    }

    record Row(UUID datasourceId) {
    }

    record Moved(DatasourceEnvironment environment) {
    }

    private interface CheckedMethod {
        void accept(Class<?> type, Method method);
    }

    private static void forEachChecked(CheckedMethod action) {
        for (var type : NetworkZoneRules.guarded()) {
            for (var method : type.getMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && NetworkZoneRules.rule(type, method) == Rule.CHECKED) {
                    action.accept(type, method);
                }
            }
        }
    }

    private static Scan scan(Class<?> type, Method method) {
        var scan = new Scan(type);
        var where = type.getSimpleName() + "." + method.getName();
        for (var parameter : method.getParameters()) {
            var walk = new Walk(scan, true, scan.unknownInArguments);
            walk.inspect(where + "(" + parameter.getName() + ")", parameter.getName(),
                    parameter.getParameterizedType(), NetworkZoneRules.parameterNames(type), Map.of(), 0);
            scan.argumentsYield |= walk.found;
        }
        var walk = new Walk(scan, false, scan.unknownInResult);
        walk.inspect(where + " -> ", null, method.getGenericReturnType(), Map.of(), Map.of(), 0);
        scan.resultYields = walk.found;
        return scan;
    }

    private static boolean readable(Type type) {
        if (type instanceof ParameterizedType parameterized) {
            return readable(parameterized.getRawType())
                    && Arrays.stream(parameterized.getActualTypeArguments()).allMatch(t -> readable(t));
        }
        if (!(type instanceof Class<?> cls)) {
            return false;
        }
        return cls.isPrimitive() || cls.isRecord() || cls.isEnum() || cls == Void.class || cls == Boolean.class
                || Number.class.isAssignableFrom(cls) || cls == String.class || cls == UUID.class
                || cls == Instant.class || cls == Optional.class || cls == PageResponse.class
                || Collection.class.isAssignableFrom(cls);
    }

    /** What one method's signature carries. */
    private static final class Scan {
        final Class<?> service;
        final List<String> unknownInArguments = new ArrayList<>();
        final List<String> unknownInResult = new ArrayList<>();
        boolean argumentsYield;
        boolean resultYields;

        Scan(Class<?> service) {
            this.service = service;
        }

        boolean yieldsReference() {
            return argumentsYield || resultYields;
        }
    }

    /**
     * A static mirror of {@link ReferenceCollector}: a container passes its name to its elements,
     * project records are read component by component, arguments read the interface's extra
     * component names and environments, results read the common names only.
     */
    private static final class Walk {
        private final Scan scan;
        private final boolean argument;
        private final List<String> unknown;
        private final Set<Type> seen = new HashSet<>();
        boolean found;

        Walk(Scan scan, boolean argument, List<String> unknown) {
            this.scan = scan;
            this.argument = argument;
            this.unknown = unknown;
        }

        void inspect(String where, String name, Type type, Map<String, ReferenceKind> names,
                     Map<TypeVariable<?>, Type> bindings, int depth) {
            if (type instanceof TypeVariable<?> variable && bindings.containsKey(variable)) {
                inspect(where, name, bindings.get(variable), names, bindings, depth);
                return;
            }
            if (type == UUID.class) {
                uuid(where, name, names);
                return;
            }
            if (type == DatasourceEnvironment.class) {
                found |= argument;
                return;
            }
            if (argument && (type == CreateDatasourceCommand.class || type == UpdateDatasourceCommand.class)) {
                found = true;
            }
            if (type instanceof GenericArrayType || type instanceof Class<?> cls && cls.isArray()) {
                var component = type instanceof GenericArrayType array
                        ? array.getGenericComponentType() : ((Class<?>) type).getComponentType();
                if (!(component instanceof Class<?> c && (c.isPrimitive() || c == String.class))) {
                    unknown.add(where + "[] is not read");
                }
                return;
            }
            if (unwalkable(type)) {
                // The guard would read the actual value behind it; this test cannot, so it fails closed.
                unknown.add(where + " cannot be checked: " + type.getTypeName());
                return;
            }
            if (type instanceof ParameterizedType parameterized && parameterized.getRawType() instanceof Class<?> raw) {
                if (Collection.class.isAssignableFrom(raw) || raw == Optional.class
                        || Map.class.isAssignableFrom(raw)) {
                    if (beyondDepth(where, type, depth)) {
                        return;
                    }
                    for (var argumentType : parameterized.getActualTypeArguments()) {
                        inspect(where + "<>", name, resolve(argumentType, bindings), names, bindings, depth + 1);
                    }
                } else if (raw.isRecord()) {
                    var bound = new HashMap<TypeVariable<?>, Type>();
                    var variables = raw.getTypeParameters();
                    var actual = parameterized.getActualTypeArguments();
                    for (int i = 0; i < variables.length; i++) {
                        bound.put(variables[i], resolve(actual[i], bindings));
                    }
                    record(where, parameterized, raw, bound, depth);
                }
                return;
            }
            if (type instanceof Class<?> cls && cls.isRecord()) {
                record(where, cls, cls, Map.of(), depth);
            }
        }

        /** Types whose values the guard walks but whose static type says nothing about them. */
        private static boolean unwalkable(Type type) {
            if (type instanceof TypeVariable<?> || type instanceof WildcardType) {
                return true;
            }
            if (!(type instanceof Class<?> cls)) {
                return false;
            }
            return cls == Object.class || cls.getName().startsWith(ReferenceCollector.PROJECT_PACKAGE)
                    && !cls.isRecord() && !cls.isEnum();
        }

        /** The guard stops at {@link ReferenceCollector#MAX_DEPTH}; ids past it are never read. */
        private boolean beyondDepth(String where, Type type, int depth) {
            if (depth <= ReferenceCollector.MAX_DEPTH) {
                return false;
            }
            if (carriesIds(type, new HashSet<>())) {
                unknown.add(where + " is deeper than the guard reads: " + type.getTypeName());
            }
            return true;
        }

        private static boolean carriesIds(Type type, Set<Type> visited) {
            if (type == UUID.class || unwalkable(type)) {
                return true;
            }
            if (!visited.add(type)) {
                return false;
            }
            if (type instanceof ParameterizedType parameterized) {
                return carriesIds(parameterized.getRawType(), visited)
                        || Arrays.stream(parameterized.getActualTypeArguments()).anyMatch(t -> carriesIds(t, visited));
            }
            return type instanceof Class<?> cls && cls.isRecord()
                    && cls.getName().startsWith(ReferenceCollector.PROJECT_PACKAGE)
                    && Arrays.stream(cls.getRecordComponents()).anyMatch(c -> carriesIds(c.getGenericType(), visited));
        }

        private void uuid(String where, String name, Map<String, ReferenceKind> names) {
            if (name == null) {
                // A bare returned id names nothing the guard could filter on, and reveals nothing.
                return;
            }
            if (names.containsKey(name) || ReferenceCollector.COMMON_NAMES.containsKey(name)) {
                found = true;
            } else if (!(argument ? NetworkZoneRules.ignoredArgumentIds(scan.service)
                    : NetworkZoneRules.ignoredResultIds(scan.service)).contains(name)) {
                unknown.add(where);
            }
        }

        private void record(String where, Type key, Class<?> cls, Map<TypeVariable<?>, Type> bindings, int depth) {
            if (!cls.getName().startsWith(ReferenceCollector.PROJECT_PACKAGE) || !seen.add(key)
                    || beyondDepth(where, key, depth)) {
                return;
            }
            var names = new HashMap<String, ReferenceKind>(
                    argument ? NetworkZoneRules.componentNames(scan.service) : Map.of());
            if (ReferenceCollector.DATASOURCE_RECORDS.contains(cls)) {
                names.put("id", ReferenceKind.DATASOURCE);
            }
            for (var component : cls.getRecordComponents()) {
                inspect(where + "." + component.getName(), component.getName(),
                        resolve(component.getGenericType(), bindings), names, bindings, depth + 1);
            }
        }

        private static Type resolve(Type type, Map<TypeVariable<?>, Type> bindings) {
            return type instanceof TypeVariable<?> variable ? bindings.getOrDefault(variable, type) : type;
        }
    }
}
