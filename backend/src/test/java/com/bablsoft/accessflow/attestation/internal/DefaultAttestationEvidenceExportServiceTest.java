package com.bablsoft.accessflow.attestation.internal;

import com.bablsoft.accessflow.CsvTestSupport;
import com.bablsoft.accessflow.attestation.api.AttestationCampaignNotFoundException;
import com.bablsoft.accessflow.attestation.api.AttestationItemDecision;
import com.bablsoft.accessflow.attestation.internal.config.AttestationProperties;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationCampaignEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.entity.AttestationItemEntity;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationCampaignRepository;
import com.bablsoft.accessflow.attestation.internal.persistence.repo.AttestationItemRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultAttestationEvidenceExportServiceTest {

    @Mock AttestationCampaignRepository campaignRepository;
    @Mock AttestationItemRepository itemRepository;

    private final UUID campaignId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();

    private DefaultAttestationEvidenceExportService service(int maxRows) {
        return new DefaultAttestationEvidenceExportService(campaignRepository, itemRepository,
                new AttestationProperties(null, null, maxRows));
    }

    private AttestationCampaignEntity campaign() {
        var c = new AttestationCampaignEntity();
        c.setId(campaignId);
        c.setOrganizationId(orgId);
        c.setName("Q3 review");
        return c;
    }

    private AttestationItemEntity item(String email) {
        var i = new AttestationItemEntity();
        i.setId(UUID.randomUUID());
        i.setCampaignId(campaignId);
        i.setDatasourceName("Production");
        i.setSubjectUserEmail(email);
        i.setDecision(AttestationItemDecision.CERTIFIED);
        return i;
    }

    @Test
    void exportProducesCsvWithHeaderAndRows() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(campaign()));
        when(itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId))
                .thenReturn(List.of(item("alice@example.com"), item("bob@example.com")));

        var export = service(50_000).export(campaignId, orgId);
        var csv = new String(export.content(), StandardCharsets.UTF_8);

        assertThat(export.rowCount()).isEqualTo(2);
        assertThat(export.truncated()).isFalse();
        assertThat(export.filename()).contains(campaignId.toString());
        assertThat(csv).contains("subject_email").contains("alice@example.com")
                .contains("bob@example.com");
    }

    @Test
    void exportCarriesTheConfiguredAndEffectiveRowLimit() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(campaign()));
        var limited = item("alice@example.com");
        limited.setRowLimitOverride(5_000);
        limited.setEffectiveRowLimit(1_000);
        limited.setRowLimitSource("datasource_cap");
        when(itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId))
                .thenReturn(List.of(limited, item("bob@example.com")));

        var csv = new String(service(50_000).export(campaignId, orgId).content(),
                StandardCharsets.UTF_8);
        var lines = csv.split("\r\n");

        var header = List.of(lines[0].split(",", -1));
        var alice = List.of(lines[1].split(",", -1));
        var bob = List.of(lines[2].split(",", -1));
        int override = header.indexOf("row_limit_override");
        assertThat(header.get(override + 1)).isEqualTo("effective_row_limit");
        assertThat(header.get(override + 2)).isEqualTo("row_limit_source");
        assertThat(alice.subList(override, override + 3))
                .containsExactly("5000", "1000", "datasource_cap");
        // An item snapshotted before the evidence existed exports empty cells, not zero.
        assertThat(bob.subList(override, override + 3)).containsExactly("", "", "");
    }

    @ParameterizedTest
    @MethodSource(CsvTestSupport.FORMULA_LEADS)
    void textCellsCannotOpenAsAFormula(String lead) {
        var campaign = campaign();
        campaign.setName(lead + "campaign");
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(campaign));
        var item = item(lead + "mail@example.com");
        item.setDatasourceName(lead + "ds");
        item.setSubjectUserDisplayName(lead + "Name");
        item.setDecisionComment(lead + "comment");
        item.setConnectorId(UUID.randomUUID());
        item.setConnectorName(lead + "connector");
        item.setAllowedOperations(new String[] {lead + "op", "getInvoice"});
        item.setRemovedOperations(new String[] {lead + "op"});
        when(itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId))
                .thenReturn(List.of(item));

        var records = CsvTestSupport.records(service(50_000).export(campaignId, orgId).content());
        var header = records.get(0);
        var row = records.get(1);

        assertThat(row.subList(0, 2)).containsExactly(item.getId().toString(),
                campaignId.toString());
        assertThat(row.subList(2, 6)).containsExactly("'" + lead + "campaign", "'" + lead + "ds",
                "'" + lead + "mail@example.com", "'" + lead + "Name");
        assertThat(row.get(header.indexOf("decision"))).isEqualTo("CERTIFIED");
        assertThat(row.get(header.indexOf("decision_comment"))).isEqualTo("'" + lead + "comment");
        assertThat(row.subList(header.indexOf("connector_name"), row.size())).containsExactly(
                "'" + lead + "connector", "false", "'" + lead + "op;getInvoice", "'" + lead + "op");
    }

    @Test
    void aNegativeNumberStaysANumber() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(campaign()));
        var item = item("alice@example.com");
        item.setRowLimitOverride(-1);
        when(itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId))
                .thenReturn(List.of(item));

        var records = CsvTestSupport.records(service(50_000).export(campaignId, orgId).content());

        assertThat(records.get(1).get(records.get(0).indexOf("row_limit_override")))
                .isEqualTo("-1");
    }

    @Test
    void exportTruncatesBeyondCap() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(campaign()));
        when(itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId))
                .thenReturn(List.of(item("a@x.com"), item("b@x.com"), item("c@x.com")));

        var export = service(2).export(campaignId, orgId);

        assertThat(export.truncated()).isTrue();
        assertThat(export.rowCount()).isEqualTo(2);
    }

    @Test
    void exportThrowsWhenCampaignMissing() {
        lenient().when(itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId))
                .thenReturn(List.of());
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service(50_000).export(campaignId, orgId))
                .isInstanceOf(AttestationCampaignNotFoundException.class);
    }

    @Test
    void exportCarriesConnectorColumnsAndRemovedOperations() {
        when(campaignRepository.findByIdAndOrganizationId(campaignId, orgId))
                .thenReturn(Optional.of(campaign()));
        var connectorItem = item("carol@example.com");
        connectorItem.setDatasourceName(null);
        connectorItem.setConnectorId(UUID.randomUUID());
        connectorItem.setConnectorName("Billing API");
        connectorItem.setCanOverrideVariables(true);
        connectorItem.setAllowedOperations(new String[] {"getInvoice", "legacyExport"});
        connectorItem.setRemovedOperations(new String[] {"legacyExport"});
        when(itemRepository.findByCampaignIdOrderByCreatedAtAsc(campaignId))
                .thenReturn(List.of(connectorItem, item("dave@example.com")));

        var content = service(50_000).export(campaignId, orgId).content();
        var records = CsvTestSupport.records(content);

        var header = records.get(0);
        var carol = records.get(1);
        var dave = records.get(2);
        int connector = header.indexOf("connector_name");
        // The ';' is a separator to some readers, so the cell that holds one is quoted.
        assertThat(new String(content, StandardCharsets.UTF_8))
                .contains(",\"getInvoice;legacyExport\",legacyExport\r\n");
        assertThat(header.subList(connector, connector + 4)).containsExactly("connector_name",
                "can_override_variables", "allowed_operations", "removed_operations");
        assertThat(carol.subList(connector, connector + 4))
                .containsExactly("Billing API", "true", "getInvoice;legacyExport", "legacyExport");
        assertThat(carol.get(header.indexOf("datasource_name"))).isEmpty();
        assertThat(dave.subList(connector, connector + 4)).containsExactly("", "", "", "");
    }
}
