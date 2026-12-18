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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Finds datasource-scoped references in arguments and results by convention: a {@code UUID}
 * record component named after what it points at ({@code datasourceId}, {@code queryRequestId},
 * {@code requestGroupId}, plus any names the guarded interface adds), the {@code id} of a record
 * that describes a datasource, and an {@code environment} a datasource would be put in. Walks
 * project records, collections and optionals, a few levels deep.
 */
final class ReferenceCollector {

    static final Map<String, ReferenceKind> COMMON_NAMES = Map.of(
            "datasourceId", ReferenceKind.DATASOURCE,
            "queryRequestId", ReferenceKind.QUERY_REQUEST,
            "requestGroupId", ReferenceKind.REQUEST_GROUP);

    /** Records whose own {@code id} is a datasource id. */
    static final Set<Class<?>> DATASOURCE_RECORDS = Set.of(DatasourceView.class, DatasourceRef.class,
            DatasourceConnectionDescriptor.class, AccessRequestService.DatasourceOption.class);

    private static final String PROJECT_PACKAGE = "com.bablsoft.accessflow.";
    private static final int MAX_DEPTH = 5;
    private static final ClassValue<RecordComponent[]> COMPONENTS = new ClassValue<>() {
        @Override
        protected RecordComponent[] computeValue(Class<?> type) {
            return type.getRecordComponents();
        }
    };

    private ReferenceCollector() {
    }

    /**
     * References in one method argument: the argument itself when it is a named {@code UUID}, else
     * whatever its records carry. A datasource create with no environment, or an update that
     * clears it, would place the datasource in the unset environment.
     */
    static void collectArgument(String parameterName, Object value, Map<String, ReferenceKind> parameterNames,
                                Map<String, ReferenceKind> componentNames, References out) {
        if (value instanceof UUID id) {
            var kind = parameterNames.getOrDefault(parameterName, COMMON_NAMES.get(parameterName));
            if (kind != null) {
                out.add(kind, id);
            }
            return;
        }
        if (value instanceof CreateDatasourceCommand create && create.environment() == null) {
            out.addEnvironment(null);
        }
        if (value instanceof UpdateDatasourceCommand update && update.environment() == null
                && Boolean.TRUE.equals(update.clearEnvironment())) {
            out.addEnvironment(null);
        }
        collect(value, componentNames, out, 0, true);
    }

    /**
     * References in a returned value or one element of it. Environments are left out: a result is
     * decided by the datasources it names, and one outside the zone reads as not found.
     */
    static References collectResult(Object value) {
        var out = new References();
        collect(value, Map.of(), out, 0, false);
        return out;
    }

    private static void collect(Object value, Map<String, ReferenceKind> extraNames, References out, int depth,
                                boolean environments) {
        if (value == null || depth > MAX_DEPTH) {
            return;
        }
        switch (value) {
            case Optional<?> optional -> optional.ifPresent(v -> collect(v, extraNames, out, depth + 1, environments));
            case Collection<?> collection -> collection.forEach(v -> collect(v, extraNames, out, depth + 1, environments));
            case Record record -> collectRecord(record, extraNames, out, depth, environments);
            default -> {
                // scalars, maps and non-project types carry no references
            }
        }
    }

    private static void collectRecord(Record record, Map<String, ReferenceKind> extraNames, References out,
                                      int depth, boolean environments) {
        var type = record.getClass();
        if (!type.getName().startsWith(PROJECT_PACKAGE)) {
            return;
        }
        boolean datasourceRecord = DATASOURCE_RECORDS.contains(type);
        for (var component : COMPONENTS.get(type)) {
            var name = component.getName();
            var value = read(component, record);
            if (value instanceof UUID id) {
                var kind = datasourceRecord && "id".equals(name)
                        ? ReferenceKind.DATASOURCE
                        : extraNames.getOrDefault(name, COMMON_NAMES.get(name));
                if (kind != null) {
                    out.add(kind, id);
                }
            } else if (value instanceof DatasourceEnvironment environment) {
                if (environments) {
                    out.addEnvironment(environment);
                }
            } else {
                collect(value, extraNames, out, depth + 1, environments);
            }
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
