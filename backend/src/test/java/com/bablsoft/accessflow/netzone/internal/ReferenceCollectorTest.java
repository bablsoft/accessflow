package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.access.api.AccessRequestService;
import com.bablsoft.accessflow.core.api.CreateDatasourceCommand;
import com.bablsoft.accessflow.core.api.CreateDatasourceReviewerCommand;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DatasourceRef;
import com.bablsoft.accessflow.core.api.DatasourceScope;
import com.bablsoft.accessflow.core.api.UpdateDatasourceCommand;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReferenceCollectorTest {

    private static final UUID ID = UUID.randomUUID();

    @Test
    void aNamedUuidParameterIsAReference() {
        var out = new References();
        ReferenceCollector.collectArgument("datasourceId", ID, Map.of(), Map.of(), out);
        ReferenceCollector.collectArgument("id", ID, Map.of("id", ReferenceKind.REQUEST_GROUP), Map.of(), out);
        ReferenceCollector.collectArgument("organizationId", UUID.randomUUID(), Map.of(), Map.of(), out);

        assertThat(out.refs()).containsExactly(new References.Ref(ReferenceKind.DATASOURCE, ID),
                new References.Ref(ReferenceKind.REQUEST_GROUP, ID));
    }

    @Test
    void recordArgumentsAreReadByComponentName() {
        var command = new CreateDatasourceReviewerCommand(ID, UUID.randomUUID(), UUID.randomUUID(), null, null);
        var out = new References();

        ReferenceCollector.collectArgument("command", command, Map.of(), Map.of(), out);

        assertThat(out.refs()).containsExactly(new References.Ref(ReferenceKind.DATASOURCE, ID));
    }

    @Test
    void extraComponentNamesApplyInsideArguments() {
        record Command(UUID policyId) {
        }
        var out = new References();

        ReferenceCollector.collectArgument("command", new Command(ID), Map.of(),
                Map.of("policyId", ReferenceKind.RETENTION_POLICY), out);

        assertThat(out.refs()).containsExactly(new References.Ref(ReferenceKind.RETENTION_POLICY, ID));
    }

    @Test
    void theIdOfADatasourceRecordIsADatasource() {
        var nested = List.of(Optional.of(new DatasourceRef(ID, "orders")),
                new AccessRequestService.DatasourceOption(ID, "orders"));

        var out = ReferenceCollector.collectResult(nested);

        assertThat(out.refs()).containsExactly(new References.Ref(ReferenceKind.DATASOURCE, ID));
    }

    @Test
    void environmentsAreCollectedFromArgumentsOnly() {
        var scope = new DatasourceScope(UUID.randomUUID(), null, DatasourceEnvironment.STAGING);
        var out = new References();
        ReferenceCollector.collectArgument("scope", scope, Map.of(), Map.of(), out);

        assertThat(out.environments()).containsExactly(DatasourceEnvironment.STAGING);
        assertThat(out.unsetEnvironment()).isFalse();
        assertThat(ReferenceCollector.collectResult(scope).isEmpty()).isTrue();
    }

    @Test
    void creatingWithoutOrClearingTheEnvironmentTargetsUnset() {
        var create = mock(CreateDatasourceCommand.class);
        var created = new References();
        ReferenceCollector.collectArgument("command", create, Map.of(), Map.of(), created);
        assertThat(created.unsetEnvironment()).isTrue();

        var clear = mock(UpdateDatasourceCommand.class);
        when(clear.clearEnvironment()).thenReturn(true);
        var cleared = new References();
        ReferenceCollector.collectArgument("command", clear, Map.of(), Map.of(), cleared);
        assertThat(cleared.unsetEnvironment()).isTrue();

        var keep = mock(UpdateDatasourceCommand.class);
        var kept = new References();
        ReferenceCollector.collectArgument("command", keep, Map.of(), Map.of(), kept);
        assertThat(kept.isEmpty()).isTrue();

        var move = mock(UpdateDatasourceCommand.class);
        when(move.environment()).thenReturn(DatasourceEnvironment.PRODUCTION);
        when(move.clearEnvironment()).thenReturn(true);
        var moved = new References();
        ReferenceCollector.collectArgument("command", move, Map.of(), Map.of(), moved);
        assertThat(moved.unsetEnvironment()).isFalse();
        assertThat(moved.environments()).containsExactly(DatasourceEnvironment.PRODUCTION);
    }

    @Test
    void scalarsMapsAndForeignRecordsCarryNothing() {
        assertThat(ReferenceCollector.collectResult(null).isEmpty()).isTrue();
        assertThat(ReferenceCollector.collectResult("text").isEmpty()).isTrue();
        assertThat(ReferenceCollector.collectResult(Map.of("datasourceId", ID)).isEmpty()).isTrue();
        assertThat(ReferenceCollector.collectResult(new java.net.UnixDomainSocketAddress[0]).isEmpty()).isTrue();
        var out = new References();
        out.add(ReferenceKind.DATASOURCE, null);
        assertThat(out.isEmpty()).isTrue();
    }

    @Test
    void aContainerPassesItsNameToItsElements() {
        var other = UUID.randomUUID();
        var out = new References();
        ReferenceCollector.collectArgument("datasourceId", List.of(ID, other), Map.of(), Map.of(), out);
        ReferenceCollector.collectArgument("queryRequestId", Optional.of(ID), Map.of(), Map.of(), out);
        ReferenceCollector.collectArgument("organizationId", List.of(UUID.randomUUID()), Map.of(), Map.of(), out);

        assertThat(out.refs()).containsExactly(new References.Ref(ReferenceKind.DATASOURCE, ID),
                new References.Ref(ReferenceKind.DATASOURCE, other),
                new References.Ref(ReferenceKind.QUERY_REQUEST, ID));
    }

    @Test
    void mapsAreReadKeysAndValuesUnderTheirName() {
        record Holder(Map<UUID, String> datasourceId, Map<String, DatasourceRef> byName) {
        }
        var other = UUID.randomUUID();

        var out = ReferenceCollector.collectResult(new Holder(Map.of(ID, "x"), Map.of("y", new DatasourceRef(other, "y"))));

        assertThat(out.refs()).containsExactlyInAnyOrder(new References.Ref(ReferenceKind.DATASOURCE, ID),
                new References.Ref(ReferenceKind.DATASOURCE, other));
    }

    @Test
    void idsInRecordCollectionsAreReadByComponentName() {
        record Command(List<UUID> datasourceId, Optional<UUID> requestGroupId) {
        }
        var out = new References();

        ReferenceCollector.collectArgument("command", new Command(List.of(ID), Optional.of(ID)), Map.of(), Map.of(),
                out);

        assertThat(out.refs()).containsExactly(new References.Ref(ReferenceKind.DATASOURCE, ID),
                new References.Ref(ReferenceKind.REQUEST_GROUP, ID));
    }

    @Test
    void anUnnamedIdCarriesNothing() {
        assertThat(ReferenceCollector.collectResult(ID).isEmpty()).isTrue();
        assertThat(ReferenceCollector.collectResult(List.of(ID)).isEmpty()).isTrue();
    }

    @Test
    void theDeepestRecordStillYieldsItsIds() {
        Object value = new DatasourceRef(ID, "deep");
        for (int i = 0; i < 5; i++) {
            value = List.of(value);
        }

        assertThat(ReferenceCollector.collectResult(value).refs())
                .containsExactly(new References.Ref(ReferenceKind.DATASOURCE, ID));
    }

    @Test
    void nestingIsBounded() {
        Object value = new DatasourceRef(ID, "deep");
        for (int i = 0; i < 20; i++) {
            value = List.of(value);
        }

        assertThat(ReferenceCollector.collectResult(value).isEmpty()).isTrue();
    }
}
