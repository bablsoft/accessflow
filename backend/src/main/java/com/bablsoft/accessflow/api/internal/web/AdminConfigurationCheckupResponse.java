package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.api.internal.ConfigurationCheckStatus;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationSeverity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

record AdminConfigurationCheckupResponse(
        Instant evaluatedAt,
        Summary summary,
        List<AreaState> areas,
        List<Check> checks) {

    record Summary(int critical, int warning, int info) {
    }

    record AreaState(ConfigurationArea area, boolean configured) {
    }

    record Check(
            ConfigurationCheck code,
            ConfigurationArea area,
            ConfigurationSeverity severity,
            ConfigurationCheckStatus status,
            int findingCount,
            List<Finding> findings) {
    }

    record Finding(UUID subjectId, String subjectName, Map<String, String> args) {
    }

    static AdminConfigurationCheckupResponse from(ConfigurationCheckupView view) {
        return new AdminConfigurationCheckupResponse(
                view.evaluatedAt(),
                new Summary(view.summary().critical(), view.summary().warning(), view.summary().info()),
                view.areas().stream()
                        .map(state -> new AreaState(state.area(), state.configured()))
                        .toList(),
                view.checks().stream().map(AdminConfigurationCheckupResponse::check).toList());
    }

    private static Check check(ConfigurationCheckupView.CheckResult result) {
        return new Check(
                result.check(),
                result.check().area(),
                result.check().severity(),
                result.status(),
                result.findingCount(),
                result.findings().stream()
                        .map(finding -> new Finding(finding.subjectId(), finding.subjectName(), finding.args()))
                        .toList());
    }
}
