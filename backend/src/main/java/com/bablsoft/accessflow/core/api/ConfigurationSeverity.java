package com.bablsoft.accessflow.core.api;

/** How bad a failed {@link ConfigurationCheck} is, most severe first — the order checks are listed in. */
public enum ConfigurationSeverity {
    /** Requests cannot complete, or a key that protects the installation is public. */
    CRITICAL,
    /** Something works less well than the administrator is likely to expect. */
    WARNING,
    /** Worth knowing; nothing is broken. */
    INFO
}
