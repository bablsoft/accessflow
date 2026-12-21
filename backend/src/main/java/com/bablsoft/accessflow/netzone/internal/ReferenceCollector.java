package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.access.api.AccessRequestService;
import com.bablsoft.accessflow.core.api.CreateDatasourceCommand;
import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DatasourceView;
import com.bablsoft.accessflow.core.api.UpdateDatasourceCommand;

import java.lang.reflect.RecordComponent;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Finds datasource-scoped references in arguments and results by convention: a {@code UUID}
 * parameter or record component named after what it points at ({@code datasourceId},
 * {@code queryRequestId}, {@code requestGroupId}, plus any names the guarded interface adds), the
 * {@code id} of a record that describes a datasource, and an {@code environment} a datasource would
 * be put in. Walks project records, collections, optionals and maps, a few levels deep; a container
 * passes its name to its elements, so a {@code List<UUID> datasourceId} is read like a
 * {@code UUID datasourceId}.
 */
final class ReferenceCollector {

    static final Map<String, ReferenceKind> COMMON_NAMES = Map.of(
            "datasourceId", ReferenceKind.DATASOURCE,
            "queryRequestId", ReferenceKind.QUERY_REQUEST,
            "requestGroupId", ReferenceKind.REQUEST_GROUP);

    /** Records whose own {@code id} is a datasource id. */
    static final Set<Class<?>> DATASOURCE_RECORDS = Set.of(DatasourceView.class, DatasourceRef.class,
            DatasourceConnectionDescriptor.class, AccessRequestService.DatasourceOption.class);

    static final String PROJECT_PACKAGE = "com.bablsoft.accessflow.";
    static final int MAX_DEPTH = 5;
    private static final ClassValue<RecordComponent[]> COMPONENTS = new ClassValue<>() {
        @Override
        protected RecordComponent[] computeValue(Class<?> type) {
            return type.getRecordComponents();
        }
    };

    private ReferenceCollector() {
    }

    /**
     * References in one method argument: the argument itself (or its elements) when it is a named
     * {@code UUID}, else whatever its records carry. A datasource create with no environment, or an
     * update that clears it, would place the datasource in the unset environment.
     */
    static void collectArgument(String parameterName, Object value, Map<String, ReferenceKind> parameterNames,
                                Map<String, ReferenceKind> componentNames, References out) {
        if (value instanceof CreateDatasourceCommand create && create.environment() == null) {
            out.addEnvironment(null);
        }
        if (value instanceof UpdateDatasourceCommand update && update.environment() == null
                && Boolean.TRUE.equals(update.clearEnvironment())) {
            out.addEnvironment(null);
        }
        new Walk(componentNames, out, true).value(parameterName, value, parameterNames, 0);
    }

    /**
     * References in a returned value or one element of it. Environments are left out: a result is
     * decided by the datasources it names, and one outside the zone reads as not found.
     */
    static References collectResult(Object value) {
        var out = new References();
        new Walk(Map.of(), out, false).value(null, value, Map.of(), 0);
        return out;
    }

    private record Walk(Map<String, ReferenceKind> componentNames, References out, boolean environments) {

        /** {@code value}, reached under {@code name}, which is looked up in {@code names}. */
        void value(String name, Object value, Map<String, ReferenceKind> names, int depth) {
            // A leaf is read where it is found; only containers and records count against the depth.
            if (value == null || (depth > MAX_DEPTH && !(value instanceof UUID)
                    && !(value instanceof DatasourceEnvironment))) {
                return;
            }
            switch (value) {
                case UUID id -> {
                    var kind = name == null ? null : names.getOrDefault(name, COMMON_NAMES.get(name));
                    if (kind != null) {
                        out.add(kind, id);
                    }
                }
                case DatasourceEnvironment environment -> {
                    if (environments) {
                        out.addEnvironment(environment);
                    }
                }
                case Optional<?> optional -> optional.ifPresent(v -> value(name, v, names, depth + 1));
                case Collection<?> collection -> collection.forEach(v -> value(name, v, names, depth + 1));
                case Map<?, ?> map -> map.forEach((k, v) -> {
                    value(name, k, names, depth + 1);
                    value(name, v, names, depth + 1);
                });
                case Record record -> record(record, depth);
                default -> {
                    // scalars and non-project types carry no references
                }
            }
        }

        private void record(Record record, int depth) {
            var type = record.getClass();
            if (!type.getName().startsWith(PROJECT_PACKAGE)) {
                return;
            }
            var names = DATASOURCE_RECORDS.contains(type) ? withDatasourceId() : componentNames;
            for (var component : COMPONENTS.get(type)) {
                value(component.getName(), read(component, record), names, depth + 1);
            }
        }

        private Map<String, ReferenceKind> withDatasourceId() {
            var names = new HashMap<>(componentNames);
            names.put("id", ReferenceKind.DATASOURCE);
            return names;
        }
    }

    private static Object read(RecordComponent component, Record record) {
        try {
            var accessor = component.getAccessor();
            accessor.setAccessible(true);
            return accessor.invoke(record);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot read " + component, ex);
        }
    }
}
