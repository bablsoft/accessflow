package com.bablsoft.accessflow.changeledger.internal.web;

import com.bablsoft.accessflow.changeledger.api.ChangeLedgerSettings;

import java.time.Instant;
import java.util.UUID;

record ChangeLedgerSettingsResponse(
        UUID datasourceId,
        boolean supported,
        boolean enabled,
        int maxRows,
        int retentionDays,
        boolean rejectUnrecordable,
        Instant updatedAt,
        Long version) {

    static ChangeLedgerSettingsResponse from(ChangeLedgerSettings settings) {
        return new ChangeLedgerSettingsResponse(settings.datasourceId(), settings.supported(),
                settings.enabled(), settings.maxRows(), settings.retentionDays(),
                settings.rejectUnrecordable(), settings.updatedAt(), settings.version());
    }
}
