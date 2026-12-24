package com.bablsoft.accessflow.changeledger.api;

/**
 * Replaces a datasource's change-ledger settings. {@code version} is the one last read, or
 * {@code null} when the datasource had no stored settings.
 */
public record UpdateChangeLedgerSettingsCommand(
        boolean enabled,
        int maxRows,
        int retentionDays,
        boolean rejectUnrecordable,
        Long version) {
}
