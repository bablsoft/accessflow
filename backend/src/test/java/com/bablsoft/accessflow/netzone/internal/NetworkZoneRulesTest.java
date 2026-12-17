package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.netzone.internal.NetworkZoneRules.Rule;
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
                assertThat(NetworkZoneRules.rule(type, method.getName()))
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
        rules.forEach((type, byName) -> byName.keySet().forEach(name ->
                assertThat(Arrays.stream(type.getMethods()).map(Method::getName))
                        .as("%s declares %s", type.getSimpleName(), name)
                        .contains(name)));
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
    void exposesNamesPerInterface() {
        assertThat(NetworkZoneRules.parameterNames(DatasourceAdminService.class))
                .containsEntry("id", ReferenceKind.DATASOURCE);
        assertThat(NetworkZoneRules.parameterNames(QueryRequestLookupService.class))
                .containsEntry("parentId", ReferenceKind.QUERY_REQUEST);
        assertThat(NetworkZoneRules.componentNames(DatasourceAdminService.class)).isEmpty();
        assertThat(NetworkZoneRules.parameterNames(UUID.class)).isEmpty();
        assertThat(NetworkZoneRules.rule(UUID.class, "toString")).isNull();
        assertThat(NetworkZoneRules.rule(DatasourceAdminService.class, "revokePermission")).isEqualTo(Rule.EXEMPT);
    }
}
