package com.bablsoft.accessflow.core.api;

/** How bad a failed {@link ConfigurationCheck} is, most severe first — the order checks are listed in. */
public enum ConfigurationSeverity {
    /** Requests cannot complete, or stored secrets are not protected. */
    CRITICAL,
    /** Something works less well than the administrator is likely to expect. */
    WARNING,
    /** Worth knowing; nothing is broken. */
    INFO
}
