package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.ManualNudgePolicy;
import com.bablsoft.accessflow.core.internal.config.ManualNudgeProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
@RequiredArgsConstructor
class DefaultManualNudgePolicy implements ManualNudgePolicy {

    private final ManualNudgeProperties properties;

    @Override
    public Instant availableAt(Instant createdAt, Instant lastNudgedAt) {
        return (lastNudgedAt != null ? lastNudgedAt : createdAt).plus(properties.cooldown());
    }
}
