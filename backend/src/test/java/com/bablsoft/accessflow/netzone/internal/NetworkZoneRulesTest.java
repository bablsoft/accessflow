package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRules.Rule;
import com.bablsoft.accessflow.schemachange.api.SchemaChangePromotionService;
import com.bablsoft.accessflow.schemachange.api.SchemaDriftService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class NetworkZoneRulesTest {

    /** A method added to a guarded interface must be classified before the build passes. */
    @Test
    void everyMethodOfEveryGuardedInterfaceIsClassified() {
        for (var type : NetworkZoneRules.guarded()) {
            for (var method : type.getMethods()) {
                if (Modifier.isStatic(method.getModifiers())) {
                    continue;
                }
                assertThat(NetworkZoneRules.rule(type, method))
                        .as("network zone rule for %s.%s", type.getSimpleName(), method.getName())
                        .isNotNull();
            }
        }
    }

    @Test
    void everyClassifiedNameIsAMethodOfItsInterface() throws Exception {
        var rulesField = NetworkZoneRules.class.getDeclaredField("RULES");
        rulesField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var rules = (java.util.Map<Class<?>, java.util.Map<String, Rule>>) rulesField.get(null);
        rules.forEach((type, byName) -> byName.keySet().forEach(key ->
                assertThat(Arrays.stream(type.getMethods())
                        .flatMap(m -> java.util.stream.Stream.of(m.getName(), m.getName() + "/" + m.getParameterCount())))
                        .as("%s declares %s", type.getSimpleName(), key)
                        .contains(key)));
    }

    /** The guard reads arguments by parameter name, so the names must survive compilation. */
    @Test
    void guardedParametersKeepTheirNames() {
        for (var type : NetworkZoneRules.guarded()) {
            for (var method : type.getMethods()) {
                for (var parameter : method.getParameters()) {
                    assertThat(parameter.isNamePresent())
                            .as("parameter names of %s.%s", type.getSimpleName(), method.getName())
                            .isTrue();
                }
            }
        }
    }

    @Test
    void exposesNamesPerInterface() throws Exception {
        assertThat(NetworkZoneRules.parameterNames(DatasourceAdminService.class))
                .containsEntry("id", ReferenceKind.DATASOURCE);
        assertThat(NetworkZoneRules.parameterNames(QueryRequestLookupService.class))
                .containsEntry("parentId", ReferenceKind.QUERY_REQUEST);
        assertThat(NetworkZoneRules.componentNames(DatasourceAdminService.class)).isEmpty();
        assertThat(NetworkZoneRules.parameterNames(SchemaDriftService.class))
                .containsEntry("environmentId", ReferenceKind.DEPLOYMENT_ENVIRONMENT)
                .containsEntry("findingId", ReferenceKind.SCHEMA_DRIFT_FINDING);
        assertThat(NetworkZoneRules.parameterNames(SchemaChangePromotionService.class))
                .containsEntry("promotionId", ReferenceKind.SCHEMA_CHANGE_PROMOTION);
        assertThat(NetworkZoneRules.componentNames(SchemaChangePromotionService.class))
                .containsEntry("environmentId", ReferenceKind.DEPLOYMENT_ENVIRONMENT);
        assertThat(NetworkZoneRules.parameterNames(UUID.class)).isEmpty();
        assertThat(NetworkZoneRules.rule(UUID.class, UUID.class.getMethod("toString"))).isNull();
        assertThat(NetworkZoneRules.rule(DatasourceAdminService.class, Arrays.stream(
                DatasourceAdminService.class.getMethods()).filter(m -> m.getName().equals("revokePermission"))
                .findFirst().orElseThrow())).isEqualTo(Rule.EXEMPT);
    }

    /** A result's own id is ignored apart from an argument named the same. */
    @Test
    void ignoredIdsAreKeptApartForArgumentsAndResults() {
        assertThat(NetworkZoneRules.ignoredArgumentIds(QueryRequestLookupService.class))
                .contains("organizationId", "excludeQueryId").doesNotContain("id");
        assertThat(NetworkZoneRules.ignoredResultIds(QueryRequestLookupService.class))
                .contains("organizationId", "id").doesNotContain("excludeQueryId");
        assertThat(NetworkZoneRules.ignoredArgumentIds(UUID.class)).isEqualTo(NetworkZoneRules.PRINCIPAL_IDS);
        assertThat(NetworkZoneRules.ignoredResultIds(UUID.class)).isEqualTo(NetworkZoneRules.PRINCIPAL_IDS);
        assertThat(NetworkZoneRules.PRINCIPAL_IDS).doesNotContain("id", "groupId", "policyId");
    }

    /** An overload never inherits its sibling's rule: each is keyed by its parameter count. */
    @Test
    void overloadsAreClassifiedOneByOne() {
        for (var type : NetworkZoneRules.guarded()) {
            var names = Arrays.stream(type.getMethods()).map(Method::getName).toList();
            for (var key : NetworkZoneRules.keys(type)) {
                if (!key.contains("/")) {
                    assertThat(names.stream().filter(key::equals))
                            .as("%s.%s is overloaded and needs a rule per parameter count", type.getSimpleName(), key)
                            .hasSize(1);
                }
            }
        }
        var shortQueue = Arrays.stream(QueryRequestLookupService.class.getMethods())
                .filter(m -> m.getName().equals("findPendingForReviewer") && m.getParameterCount() == 6)
                .findFirst().orElseThrow();
        assertThat(NetworkZoneRules.rule(QueryRequestLookupService.class, shortQueue))
                .isEqualTo(Rule.PENDING_FOR_REVIEWER_SHORT);
    }

    /**
     * A list filtered in the query must give the guard something to narrow: a filter type it
     * rewrites, or a {@code Set<UUID> datasourceIds} parameter. Otherwise it would fail only at run
     * time, on the first zone-bound call.
     */
    @Test
    void everyListFilterMethodHasSomethingToNarrow() {
        for (var type : NetworkZoneRules.guarded()) {
            for (var method : type.getMethods()) {
                if (NetworkZoneRules.rule(type, method) != Rule.LIST_FILTER) {
                    continue;
                }
                boolean filter = Arrays.stream(method.getParameterTypes())
                        .anyMatch(NetworkZoneGuard.LIST_FILTER_TYPES::contains);
                if (!filter) {
                    assertThat(NetworkZoneGuard.datasourceIdsIndex(method))
                            .as("%s.%s", type.getSimpleName(), method.getName()).isNotNegative();
                }
            }
        }
    }
}
