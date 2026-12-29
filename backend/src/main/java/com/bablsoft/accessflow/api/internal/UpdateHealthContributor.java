package com.bablsoft.accessflow.api.internal;

import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reports a newer release from the cached update status. Until one is known (the update check is
 * switched off, has not finished yet, or failed) there is nothing to report and the check passes.
 *
 * <p>Reading a stale status makes {@link UpdateCheckService} refresh it in the background, as it does
 * for every reader. The checkup never waits for that.
 */
@Component
@RequiredArgsConstructor
class UpdateHealthContributor implements ConfigurationHealthContributor {

    private final UpdateCheckService updateCheckService;

    @Override
    public Set<ConfigurationCheck> checks() {
        return Set.of(ConfigurationCheck.UPDATE_AVAILABLE);
    }

    @Override
    public List<ConfigurationFinding> findings(UUID organizationId) {
        var status = updateCheckService.status();
        if (!status.updateAvailable()) {
            return List.of();
        }
        var args = new HashMap<String, String>();
        args.put("current_version", status.currentVersion());
        args.put("latest_version", status.latestVersion());
        if (status.changelogUrl() != null) {
            args.put("changelog_url", status.changelogUrl());
        }
        return List.of(new ConfigurationFinding(ConfigurationCheck.UPDATE_AVAILABLE, null, null, args));
    }
}
