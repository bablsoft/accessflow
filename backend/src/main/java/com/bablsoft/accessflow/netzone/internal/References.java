package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceEnvironment;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The datasource-scoped references found in an argument or a result: ids to resolve, and
 * environments a write would place a datasource in ({@code null} standing for unset).
 */
final class References {

    record Ref(ReferenceKind kind, UUID id) {
    }

    private final Set<Ref> refs = new LinkedHashSet<>();
    private final Set<DatasourceEnvironment> environments = new LinkedHashSet<>();
    private boolean unsetEnvironment;

    void add(ReferenceKind kind, UUID id) {
        if (id != null) {
            refs.add(new Ref(kind, id));
        }
    }

    void addEnvironment(DatasourceEnvironment environment) {
        if (environment == null) {
            unsetEnvironment = true;
        } else {
            environments.add(environment);
        }
    }

    Set<Ref> refs() {
        return refs;
    }

    Set<DatasourceEnvironment> environments() {
        return environments;
    }

    boolean unsetEnvironment() {
        return unsetEnvironment;
    }

    boolean isEmpty() {
        return refs.isEmpty() && environments.isEmpty() && !unsetEnvironment;
    }
}
