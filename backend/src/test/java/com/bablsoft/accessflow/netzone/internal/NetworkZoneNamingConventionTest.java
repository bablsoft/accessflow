package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.internal.NetworkZoneRules.Rule;
import com.bablsoft.accessflow.core.api.PageResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The guard finds what a call touches by name. A {@code UUID} in a checked method's arguments, or
 * in a record it carries, must either be a name the guard reads or one it is told to ignore, so a
 * new {@code targetDatasourceId} or {@code List<UUID>} fails the build instead of passing unseen.
 */
class NetworkZoneNamingConventionTest {

    private static final String PROJECT = "com.bablsoft.accessflow.";

    @Test
    void everyIdInACheckedMethodIsReadOrExplicitlyIgnored() {
        var unknown = new ArrayList<String>();
        for (var type : NetworkZoneRules.guarded()) {
            for (var method : type.getMethods()) {
                if (Modifier.isStatic(method.getModifiers())
                        || NetworkZoneRules.rule(type, method) != Rule.CHECKED) {
                    continue;
                }
                var where = type.getSimpleName() + "." + method.getName();
                for (var parameter : method.getParameters()) {
                    var known = new HashSet<>(ReferenceCollector.COMMON_NAMES.keySet());
                    known.addAll(NetworkZoneRules.parameterNames(type).keySet());
                    inspect(where + "(" + parameter.getName() + ")", parameter.getName(),
                            parameter.getParameterizedType(), type, known, unknown, new HashSet<>());
                }
            }
        }
        assertThat(unknown).as("ids neither read by the guard nor in NetworkZoneRules.IGNORED_IDS").isEmpty();
    }

    /**
     * Results are filtered by what their records name, so a checked method must return records
     * (or containers of them), plain values, or nothing; any other class would pass unread.
     */
    @Test
    void everyCheckedResultIsSomethingTheGuardCanRead() {
        var unreadable = new ArrayList<String>();
        for (var type : NetworkZoneRules.guarded()) {
            for (var method : type.getMethods()) {
                if (Modifier.isStatic(method.getModifiers())
                        || NetworkZoneRules.rule(type, method) != Rule.CHECKED
                        || readable(method.getGenericReturnType())) {
                    continue;
                }
                unreadable.add(type.getSimpleName() + "." + method.getName() + " -> " + method.getGenericReturnType());
            }
        }
        assertThat(unreadable).isEmpty();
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

    private static void inspect(String where, String name, Type type, Class<?> service, Set<String> known,
                                List<String> unknown, Set<Class<?>> seen) {
        if (type == UUID.class) {
            if (!known.contains(name) && !NetworkZoneRules.IGNORED_IDS.contains(name)) {
                unknown.add(where);
            }
            return;
        }
        if (type instanceof ParameterizedType parameterized && parameterized.getRawType() instanceof Class<?> raw) {
            if (Collection.class.isAssignableFrom(raw) || raw == Optional.class || Map.class.isAssignableFrom(raw)) {
                for (var argument : parameterized.getActualTypeArguments()) {
                    inspect(where + "<>", name, argument, service, known, unknown, seen);
                }
            }
            return;
        }
        if (type instanceof Class<?> cls && cls.isRecord() && cls.getName().startsWith(PROJECT) && seen.add(cls)) {
            var componentKnown = new HashSet<>(ReferenceCollector.COMMON_NAMES.keySet());
            componentKnown.addAll(NetworkZoneRules.componentNames(service).keySet());
            if (ReferenceCollector.DATASOURCE_RECORDS.contains(cls)) {
                componentKnown.add("id");
            }
            for (var component : cls.getRecordComponents()) {
                inspect(where + "." + component.getName(), component.getName(), component.getGenericType(), service,
                        componentKnown, unknown, seen);
            }
        }
    }
}
