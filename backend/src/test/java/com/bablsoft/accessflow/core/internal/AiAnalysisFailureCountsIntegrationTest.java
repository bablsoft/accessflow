package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AiAnalysisFailureCounts;
import com.bablsoft.accessflow.core.api.AiAnalysisStatsLookupService;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.AiAnalysisEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.AiAnalysisRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the failure count of the configuration checkup (#1464) against the real schema. */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AiAnalysisFailureCountsIntegrationTest {

    private static final Instant SINCE = Instant.parse("2026-06-01T00:00:00Z");

    @Autowired AiAnalysisStatsLookupService statsLookupService;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired AiAnalysisRepository aiAnalysisRepository;

    @Test
    void countsTheOrganizationsAnalysesFromTheCutoffOn() {
        var orgId = organizationWith(
                analysis(SINCE, true),
                analysis(SINCE.plusSeconds(60), false),
                analysis(SINCE.plusSeconds(120), true),
                analysis(SINCE.minusSeconds(1), true));
        var otherOrgId = organizationWith(analysis(SINCE.plusSeconds(60), false));

        assertThat(statsLookupService.failureCountsSince(orgId, SINCE))
                .isEqualTo(new AiAnalysisFailureCounts(3, 2));
        assertThat(statsLookupService.failureCountsSince(otherOrgId, SINCE))
                .isEqualTo(new AiAnalysisFailureCounts(1, 0));
    }

    @Test
    void countsZeroWithoutAnalyses() {
        assertThat(statsLookupService.failureCountsSince(organizationWith(), SINCE))
                .isEqualTo(new AiAnalysisFailureCounts(0, 0));
    }

    private static AiAnalysisEntity analysis(Instant createdAt, boolean failed) {
        var analysis = new AiAnalysisEntity();
        analysis.setId(UUID.randomUUID());
        analysis.setAiProvider(AiProviderType.OPENAI);
        analysis.setAiModel("mock");
        analysis.setRiskLevel(RiskLevel.LOW);
        analysis.setSummary("seeded");
        analysis.setFailed(failed);
        analysis.setCreatedAt(createdAt);
        return analysis;
    }

    private UUID organizationWith(AiAnalysisEntity... analyses) {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("AI failures " + org.getId());
        org.setSlug("ai-failures-" + org.getId());
        organizationRepository.save(org);

        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(user.getId() + "@example.com");
        user.setDisplayName("Submitter");
        user.setPasswordHash("hashed");
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        userRepository.save(user);

        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(org);
        datasource.setName("ds-" + datasource.getId());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(5432);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted("unused");
        datasource.setAiAnalysisEnabled(false);
        datasourceRepository.save(datasource);

        for (var analysis : analyses) {
            var query = new QueryRequestEntity();
            query.setId(UUID.randomUUID());
            query.setDatasource(datasource);
            query.setSubmittedBy(user);
            query.setSqlText("SELECT 1");
            query.setQueryType(QueryType.SELECT);
            query.setStatus(QueryStatus.REJECTED);
            queryRequestRepository.save(query);
            analysis.setQueryRequest(query);
            aiAnalysisRepository.save(analysis);
        }
        return org.getId();
    }
}
