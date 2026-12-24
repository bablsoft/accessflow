package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.UpdateChangeLedgerSettingsCommand;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Replaces the settings as a whole; {@code version} is omitted on the first save only. */
record UpdateChangeLedgerSettingsRequest(
        @NotNull(message = "{validation.change_ledger.enabled.required}")
        Boolean enabled,
        @NotNull(message = "{validation.change_ledger.max_rows.required}")
        @Min(value = 1, message = "{validation.change_ledger.max_rows.range}")
        @Max(value = 100_000, message = "{validation.change_ledger.max_rows.range}")
        Integer maxRows,
        @NotNull(message = "{validation.change_ledger.retention_days.required}")
        @Min(value = 1, message = "{validation.change_ledger.retention_days.range}")
        @Max(value = 3650, message = "{validation.change_ledger.retention_days.range}")
        Integer retentionDays,
        @NotNull(message = "{validation.change_ledger.reject_unrecordable.required}")
        Boolean rejectUnrecordable,
        Long version) {

    UpdateChangeLedgerSettingsCommand toCommand() {
        return new UpdateChangeLedgerSettingsCommand(enabled, maxRows, retentionDays,
                rejectUnrecordable, version);
    }
}
