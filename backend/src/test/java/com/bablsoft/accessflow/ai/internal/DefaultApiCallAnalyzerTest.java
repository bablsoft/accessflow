package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiAnalyzerStrategy;
import com.bablsoft.accessflow.ai.api.AiNotConfiguredException;
import com.bablsoft.accessflow.ai.api.ApiCallAnalyzer;
import com.bablsoft.accessflow.ai.api.GeneratedSqlResult;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultApiCallAnalyzerTest {

    @Mock private AiAnalyzerStrategy strategy;
    @Mock private AiRateLimiter rateLimiter;
    @Mock private AiConfigOrganizationGuard aiConfigGuard;
    private DefaultApiCallAnalyzer analyzer;

    private final UUID orgId = UUID.randomUUID();
    private final UUID aiConfigId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        analyzer = new DefaultApiCallAnalyzer(strategy, rateLimiter, aiConfigGuard);
    }

    @Test
    void analyzeAsksWhoseConfigurationItIsBeforeTheRateLimit() {
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(new AiAnalysisResult(1,
                RiskLevel.LOW, "ok", List.of(), false, null, AiProviderType.ANTHROPIC, "m", 1, 1, List.of()));

        analyzer.analyzeApiCall(new ApiCallAnalyzer.ApiCallAnalysisInput(orgId, aiConfigId,
                "REST", "GET", "/charges", null, null, "en"));

        var order = inOrder(aiConfigGuard, rateLimiter, strategy);
        order.verify(aiConfigGuard).requireOwnedBy(aiConfigId, orgId);
        order.verify(rateLimiter).enforce(orgId);
        order.verify(strategy).analyze(any(), any(), any(), any(), any());
    }

    @Test
    void analyzeNeverReachesTheProviderWithAConfigurationOfAnotherOrganization() {
        doThrow(new AiNotConfiguredException("not here")).when(aiConfigGuard)
                .requireOwnedBy(aiConfigId, orgId);

        assertThatThrownBy(() -> analyzer.analyzeApiCall(new ApiCallAnalyzer.ApiCallAnalysisInput(
                orgId, aiConfigId, "REST", "POST", "/charges", "{}", "schema", "en")))
                .isInstanceOf(AiNotConfiguredException.class);

        // No rate-limit slot is spent on a call that is refused.
        verifyNoInteractions(rateLimiter, strategy);
    }

    @Test
    void generateNeverReachesTheProviderWithAConfigurationOfAnotherOrganization() {
        doThrow(new AiNotConfiguredException("not here")).when(aiConfigGuard)
                .requireOwnedBy(aiConfigId, orgId);

        assertThatThrownBy(() -> analyzer.generateApiCall(new ApiCallAnalyzer.ApiCallGenerationInput(
                orgId, aiConfigId, "REST", "charge a customer", "schema", "en")))
                .isInstanceOf(AiNotConfiguredException.class);

        verifyNoInteractions(rateLimiter, strategy);
    }

    @Test
    void analyzeEnforcesRateLimitAndDelegatesAsCustomDbType() {
        var result = new AiAnalysisResult(40, RiskLevel.MEDIUM, "ok", List.of(), false, null,
                AiProviderType.ANTHROPIC, "claude", 1, 2, List.of());
        when(strategy.analyze(any(), eq(DbType.CUSTOM), any(), any(), eq(aiConfigId))).thenReturn(result);

        var out = analyzer.analyzeApiCall(new ApiCallAnalyzer.ApiCallAnalysisInput(orgId, aiConfigId,
                "REST", "POST", "/charges", "{}", "schema", "en"));

        assertThat(out.riskLevel()).isEqualTo(RiskLevel.MEDIUM);
        verify(rateLimiter).enforce(orgId);
        verify(strategy).analyze(any(), eq(DbType.CUSTOM), eq("schema"), eq("en"), eq(aiConfigId));
    }

    @Test
    void generateEnforcesRateLimitAndWrapsDraft() {
        when(strategy.generateSql(any(), eq(DbType.CUSTOM), any(), any(), eq(aiConfigId)))
                .thenReturn(new GeneratedSqlResult("POST /charges {}", AiProviderType.OPENAI, "gpt", 3, 4));

        var out = analyzer.generateApiCall(new ApiCallAnalyzer.ApiCallGenerationInput(orgId, aiConfigId,
                "REST", "charge a customer", "schema", "en"));

        assertThat(out.draft()).isEqualTo("POST /charges {}");
        assertThat(out.aiProvider()).isEqualTo(AiProviderType.OPENAI);
        verify(aiConfigGuard).requireOwnedBy(aiConfigId, orgId);
        verify(rateLimiter).enforce(orgId);
    }
}
