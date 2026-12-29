package com.bablsoft.accessflow.core.api;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Extension point of the configuration checkup (#1462): a module reports what is broken or risky in
 * the configuration it owns. Implementations are discovered as Spring beans, so the {@code api}
 * module that collects them depends on none of the contributing modules.
 *
 * <p>Contract:
 * <ul>
 *   <li>Read-only and cheap. It runs on demand, on the administrator's request thread, and nothing
 *       caches the result.</li>
 *   <li>Never open a connection to a governed database and never make an outbound call. Report from
 *       what AccessFlow already knows.</li>
 *   <li>Report findings only for a check in {@link #checks()}; any other finding is dropped.</li>
 *   <li>It should not throw. If it does, all of its checks are reported as not evaluated and the
 *       other contributors still report.</li>
 *   <li>The caller opens no transaction, so a contributor that needs one declares its own. That is
 *       what keeps one failure apart from the rest: in a shared transaction, a contributor that
 *       throws would doom the commit even though the exception is caught.</li>
 * </ul>
 */
public interface ConfigurationHealthContributor {

    /**
     * The checks this contributor evaluates, so that one without a finding can be reported as
     * passed. Constant; read once at startup. No other contributor may declare the same check.
     */
    Set<ConfigurationCheck> checks();

    /** What is wrong right now, or an empty list. Installation-wide checks ignore the organization. */
    List<ConfigurationFinding> findings(UUID organizationId);

    /** Whether the areas this contributor knows about are set up at all. */
    default List<ConfigurationAreaState> areas(UUID organizationId) {
        return List.of();
    }
}
