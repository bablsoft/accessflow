package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UpdateHealthContributorTest {

    private static final Instant CHECKED_AT = Instant.parse("2026-12-29T09:00:00Z");

    @Test
    void declaresTheUpdateCheck() {
        assertThat(contributor(UpdateStatusView.unknown("2.10.0", null)).checks())
                .containsExactly(ConfigurationCheck.UPDATE_AVAILABLE);
    }

    @Test
    void reportsANewerReleaseWithBothVersionsAndTheChangelog() {
        var status = new UpdateStatusView("2.10.0", "2.11.0", true,
                "https://accessflow.io/changelog/#v2-11-0", CHECKED_AT, UpdateCheckStatus.UPDATE_AVAILABLE);

        assertThat(contributor(status).findings(UUID.randomUUID())).containsExactly(
                new ConfigurationFinding(ConfigurationCheck.UPDATE_AVAILABLE, null, null, Map.of(
                        "current_version", "2.10.0",
                        "latest_version", "2.11.0",
                        "changelog_url", "https://accessflow.io/changelog/#v2-11-0")));
    }

    @Test
    void leavesOutAChangelogTheManifestDoesNotName() {
        var status = new UpdateStatusView("2.10.0", "2.11.0", true, null, CHECKED_AT,
                UpdateCheckStatus.UPDATE_AVAILABLE);

        assertThat(contributor(status).findings(UUID.randomUUID())).singleElement()
                .satisfies(finding -> assertThat(finding.args())
                        .containsOnlyKeys("current_version", "latest_version"));
    }

    @Test
    void reportsNothingWhenUpToDateOrUnknown() {
        var upToDate = new UpdateStatusView("2.10.0", "2.10.0", false, null, CHECKED_AT,
                UpdateCheckStatus.UP_TO_DATE);

        assertThat(contributor(upToDate).findings(UUID.randomUUID())).isEmpty();
        assertThat(contributor(UpdateStatusView.unknown(null, null)).findings(UUID.randomUUID())).isEmpty();
    }

    private static UpdateHealthContributor contributor(UpdateStatusView status) {
        return new UpdateHealthContributor(() -> status);
    }
}
