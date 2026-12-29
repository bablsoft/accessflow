package com.bablsoft.accessflow.api.internal.web;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckStatus;
import com.bablsoft.accessflow.api.internal.ConfigurationCheckupView;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.ConfigurationArea;
import com.bablsoft.accessflow.core.api.ConfigurationAreaState;
import com.bablsoft.accessflow.core.api.ConfigurationCheck;
import com.bablsoft.accessflow.core.api.ConfigurationFinding;
import com.bablsoft.accessflow.core.api.ConfigurationHealthContributor;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class ConfigurationCheckupIntegrationTest {

    private static final AtomicInteger FAILED_CONTRIBUTIONS = new AtomicInteger();

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired JwtService jwtService;
    @Autowired ObjectMapper objectMapper;

    private MockMvcTester mvc;
    private OrganizationEntity org;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Checkup " + org.getId());
        org.setSlug("checkup-" + org.getId());
        organizationRepository.save(org);
    }

    /** A check no contributor declares would be missing here, one declared twice would not start. */
    @Test
    void reportsEveryCheckExactlyOnce() {
        var result = checkup(tokenFor(UserRoleType.ADMIN));

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.checks[*].code").asArray()
                .containsExactlyInAnyOrderElementsOf(
                        Arrays.stream(ConfigurationCheck.values()).<Object>map(Enum::name).toList());
    }

    @Test
    void answersInTheDocumentedShape() {
        var result = checkup(tokenFor(UserRoleType.ADMIN));

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().hasPathSatisfying("$.evaluated_at", path -> path.assertThat().isNotNull());
        assertThat(result).bodyJson().extractingPath("$.areas").asArray();
        assertThat(result).bodyJson().extractingPath("$.summary").asMap()
                .containsOnlyKeys("critical", "warning", "info");
        assertThat(result).bodyJson().extractingPath("$.checks[0]").asMap()
                .containsEntry("code", "ENCRYPTION_KEY_DEMO")
                .containsEntry("area", "SYSTEM")
                .containsEntry("severity", "CRITICAL")
                .containsEntry("status", "PASSED")
                .containsEntry("finding_count", 0)
                .containsEntry("findings", List.of());
    }

    /** No install check fails under the test keys, so this writes a failed one with the application's mapper. */
    @Test
    void writesAFailedCheckInTheDocumentedShape() {
        var view = new ConfigurationCheckupView(Instant.parse("2026-12-29T09:14:00Z"),
                new ConfigurationCheckupView.Summary(1, 0, 1),
                List.of(new ConfigurationAreaState(ConfigurationArea.REVIEW_PLANS, true)),
                List.of(failed(ConfigurationCheck.ENCRYPTION_KEY_DEMO, Map.of()),
                        failed(ConfigurationCheck.UPDATE_AVAILABLE, Map.of("latest_version", "2.11.0"))));

        var json = objectMapper.writeValueAsString(AdminConfigurationCheckupResponse.from(view));

        assertThat(objectMapper.readTree(json)).isEqualTo(objectMapper.readTree("""
                {
                  "evaluated_at": "2026-12-29T09:14:00Z",
                  "summary": { "critical": 1, "warning": 0, "info": 1 },
                  "areas": [{ "area": "REVIEW_PLANS", "configured": true }],
                  "checks": [
                    { "code": "ENCRYPTION_KEY_DEMO", "area": "SYSTEM", "severity": "CRITICAL",
                      "status": "FAILED", "finding_count": 1, "findings": [{ "args": {} }] },
                    { "code": "UPDATE_AVAILABLE", "area": "SYSTEM", "severity": "INFO",
                      "status": "FAILED", "finding_count": 1,
                      "findings": [{ "args": { "latest_version": "2.11.0" } }] }
                  ]
                }
                """));
    }

    /**
     * The failing contributor below is {@code @Transactional}: were the aggregating service so too,
     * the exception would mark the shared transaction rollback-only and the commit would answer 500.
     */
    @Test
    void survivesATransactionalContributorThatThrows() {
        var before = FAILED_CONTRIBUTIONS.get();

        var result = checkup(tokenFor(UserRoleType.ADMIN));

        assertThat(FAILED_CONTRIBUTIONS.get()).isEqualTo(before + 1);
        assertThat(result).hasStatus(200);
    }

    @Test
    void forbidsCallersWithoutThePermission() {
        assertThat(checkup(tokenFor(UserRoleType.ANALYST))).hasStatus(403);
    }

    @Test
    void rejectsUnauthenticatedCallers() {
        assertThat(mvc.get().uri("/api/v1/admin/configuration-checkup").exchange()).hasStatus(401);
    }

    private static ConfigurationCheckupView.CheckResult failed(ConfigurationCheck check, Map<String, String> args) {
        return new ConfigurationCheckupView.CheckResult(check, ConfigurationCheckStatus.FAILED, 1,
                List.of(new ConfigurationFinding(check, null, null, args)));
    }

    private MvcTestResult checkup(String token) {
        return mvc.get().uri("/api/v1/admin/configuration-checkup")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
    }

    private String tokenFor(UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(user.getId() + "@example.com");
        user.setDisplayName(role.name());
        user.setPasswordHash("hashed");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        userRepository.save(user);
        return jwtService.generateAccessToken(new UserView(
                user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(), org.getId(),
                user.isActive(), user.getAuthProvider(), user.getPasswordHash(), user.getLastLoginAt(),
                user.getPreferredLanguage(), user.isTotpEnabled(), user.getCreatedAt()));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FailingContributorConfig {

        @Bean
        FailingContributor failingContributor() {
            return new FailingContributor();
        }
    }

    static class FailingContributor implements ConfigurationHealthContributor {

        @Override
        public Set<ConfigurationCheck> checks() {
            return Set.of();
        }

        @Override
        @Transactional(readOnly = true)
        public List<ConfigurationFinding> findings(UUID organizationId) {
            FAILED_CONTRIBUTIONS.incrementAndGet();
            throw new IllegalStateException("a contributor that fails");
        }
    }
}
