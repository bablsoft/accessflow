package com.bablsoft.accessflow.attestation.api;

/**
 * Which grants a campaign snapshots at open time: datasource user grants on every active datasource
 * in the organization ({@link #ORGANIZATION}) or on a single datasource ({@link #DATASOURCE}); API
 * connector user grants on a single connector ({@link #CONNECTOR}) or on every active connector
 * ({@link #ORGANIZATION_CONNECTORS}, #1328). {@link #ORGANIZATION} deliberately stays
 * datasource-only, so an org-wide campaign scheduled before connectors were attestable keeps its scope.
 */
public enum AttestationCampaignScope {
    ORGANIZATION,
    DATASOURCE,
    CONNECTOR,
    ORGANIZATION_CONNECTORS;

    /** True for the scopes whose items are API connector grants. */
    public boolean coversConnectors() {
        return this == CONNECTOR || this == ORGANIZATION_CONNECTORS;
    }
}
