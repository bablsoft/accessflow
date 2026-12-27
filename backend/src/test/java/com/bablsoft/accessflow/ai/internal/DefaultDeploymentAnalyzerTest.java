package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisParseException;
import com.bablsoft.accessflow.ai.api.AiNotConfiguredException;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiAnalyzerStrategy;
import com.bablsoft.accessflow.ai.api.DeploymentAnalyzer;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DefaultDeploymentAnalyzerTest {

    private final UUID orgId = UUID.randomUUID();
    private final UUID aiConfigId = UUID.randomUUID();

    private AiAnalyzerStrategy strategy;
    private AiRateLimiter rateLimiter;
    private AiConfigOrganizationGuard aiConfigGuard;
    private DefaultDeploymentAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        strategy = mock(AiAnalyzerStrategy.class);
        rateLimiter = mock(AiRateLimiter.class);
        aiConfigGuard = mock(AiConfigOrganizationGuard.class);
        analyzer = new DefaultDeploymentAnalyzer(strategy, rateLimiter, aiConfigGuard);
    }

    @Test
    void asksWhoseConfigurationItIsThenEnforcesTheRateLimitBeforeCallingTheProvider() {
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(result());

        analyzer.analyzeDeployment(input("changelog: fix things"));

        var order = inOrder(aiConfigGuard, rateLimiter, strategy);
        order.verify(aiConfigGuard).requireOwnedBy(aiConfigId, orgId);
        order.verify(rateLimiter).enforce(orgId);
        order.verify(strategy).analyze(any(), any(), any(), any(), any());
    }

    @Test
    void neverReachesTheProviderWithAConfigurationOfAnotherOrganization() {
        doThrow(new AiNotConfiguredException("not here")).when(aiConfigGuard)
                .requireOwnedBy(aiConfigId, orgId);

        assertThatThrownBy(() -> analyzer.analyzeDeployment(input("changelog: fix things")))
                .isInstanceOf(AiNotConfiguredException.class);

        // No rate-limit slot is spent on a call that is refused.
        verifyNoInteractions(rateLimiter, strategy);
    }

    @Test
    void framesTheDeploymentAndDelegatesAsCustomDbType() {
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(result());

        var analysis = analyzer.analyzeDeployment(input("changelog: fix things"));

        assertThat(analysis.riskLevel()).isEqualTo(RiskLevel.HIGH);
        var prompt = ArgumentCaptor.forClass(String.class);
        // The metadata rides in the framed prompt only — passing it as the schema context too would
        // send the largest part of the prompt twice and bill the token budget twice.
        verify(strategy).analyze(prompt.capture(), eq(DbType.CUSTOM), eq(null), eq("en"),
                eq(aiConfigId));
        assertThat(prompt.getValue())
                .contains("GITHUB_ACTIONS")
                .contains("production")
                .contains("2.4.1")
                .contains("abc123")
                .contains("ghcr.io/app:2.4.1")
                .contains("changelog: fix things");
    }

    @Test
    void absentOptionalFieldsRenderAsNone() {
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(result());

        analyzer.analyzeDeployment(new DeploymentAnalyzer.DeploymentAnalysisInput(orgId, aiConfigId,
                "GENERIC", "staging", "1.0.0", null, "  ", null, null, null));

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(strategy).analyze(prompt.capture(), eq(DbType.CUSTOM), eq(null), eq(null),
                eq(aiConfigId));
        assertThat(prompt.getValue()).contains("(none)");
    }

    @Test
    void nullProviderAndEnvironmentDoNotBreakFraming() {
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(result());

        analyzer.analyzeDeployment(new DeploymentAnalyzer.DeploymentAnalysisInput(orgId, aiConfigId,
                null, null, null, null, null, null, null, null));

        verify(strategy).analyze(any(), eq(DbType.CUSTOM), eq(null), eq(null), eq(aiConfigId));
    }

    @Test
    void linkedChangesRideInTheirOwnSectionAndNeverAsSchemaContext() {
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(result());
        var linked = "#0 [DDL] status=APPROVED datasource=orders prior_ai_risk=HIGH/72\n"
                + "adds a column\nALTER TABLE orders ADD COLUMN note text";

        analyzer.analyzeDeployment(inputWithLinks(linked));

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(strategy).analyze(prompt.capture(), eq(DbType.CUSTOM), eq(null), eq("en"),
                eq(aiConfigId));
        assertThat(prompt.getValue())
                .contains("Linked database changes (each is a governed AccessFlow query request; "
                        + "prior_ai_risk is\nan earlier per-statement analysis, not a verdict on "
                        + "this deployment):\n" + linked + "\n")
                .contains("a DDL linked change")
                .doesNotContain("(none)");
        assertThat(prompt.getValue().indexOf("changelog"))
                .isLessThan(prompt.getValue().indexOf(linked));
        assertThat(prompt.getValue().indexOf(linked))
                .isLessThan(prompt.getValue().indexOf("Treat schema or data migrations"));
    }

    @Test
    void nullOrBlankLinkedChangesRenderAsNone() {
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(result());

        analyzer.analyzeDeployment(inputWithLinks(null));
        analyzer.analyzeDeployment(inputWithLinks("   "));

        var prompt = ArgumentCaptor.forClass(String.class);
        verify(strategy, times(2)).analyze(prompt.capture(), eq(DbType.CUSTOM),
                eq(null), eq("en"), eq(aiConfigId));
        assertThat(prompt.getAllValues()).allSatisfy(p -> assertThat(p)
                .contains("not a verdict on this deployment):\n(none)\n"));
    }

    @Test
    void aStrictJsonParseFailurePropagatesToTheCaller() {
        when(strategy.analyze(any(), any(), any(), any(), any()))
                .thenThrow(new AiAnalysisParseException("risk_score must be in [0, 100]"));

        assertThatThrownBy(() -> analyzer.analyzeDeployment(input(null)))
                .isInstanceOf(AiAnalysisParseException.class);
    }

    private DeploymentAnalyzer.DeploymentAnalysisInput input(String metadataContext) {
        return new DeploymentAnalyzer.DeploymentAnalysisInput(orgId, aiConfigId, "GITHUB_ACTIONS",
                "production", "2.4.1", "abc123", "ghcr.io/app:2.4.1", metadataContext, null, "en");
    }

    private DeploymentAnalyzer.DeploymentAnalysisInput inputWithLinks(String linkedChangesContext) {
        return new DeploymentAnalyzer.DeploymentAnalysisInput(orgId, aiConfigId, "GITHUB_ACTIONS",
                "production", "2.4.1", "abc123", "ghcr.io/app:2.4.1", "changelog",
                linkedChangesContext, "en");
    }

    private static AiAnalysisResult result() {
        return new AiAnalysisResult(80, RiskLevel.HIGH, "schema migration", List.of(), false, null,
                AiProviderType.ANTHROPIC, "claude-sonnet-4-20250514", 100, 50, List.of());
    }
}
