package com.bablsoft.accessflow.ai;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.ai.api.AiAnalysisResult;
import com.bablsoft.accessflow.ai.api.AiAnalyzerStrategy;
import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.api.UserView;
import com.bablsoft.accessflow.core.events.QuerySubmittedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.AiAnalysisRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/**
 * A datasource is a use of an AI configuration only inside the configuration's own organization.
 * One of another organization that still carries the id must not be counted in the owner's
 * {@code in_use_count}, must not be named in the owner's delete conflict, and must not keep the
 * owner from deleting what is theirs.
 *
 * <p>The <em>owner</em> organization has the configuration and the admin who calls; the
 * <em>other</em> organization has the datasource. Saving such a binding is refused, so the rows
 * are written through the repository, as a row saved before that check would be. Every test uses
 * rows of its own, so the class needs no cleanup beyond the reset between test classes.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AiConfigInUseOrganizationIntegrationTest {

    private static final String CONFIGS = "/api/v1/admin/ai-configs";
    /** The lookup that logs is package-private in {@code core}: its logger is named, not referenced. */
    private static final String LOOKUP_LOGGER =
            "com.bablsoft.accessflow.core.internal.DefaultDatasourceLookupService";

    @Autowired WebApplicationContext context;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired AiAnalysisRepository aiAnalysisRepository;
    @Autowired AiConfigRepository aiConfigRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JwtService jwtService;

    @MockitoBean AiAnalyzerStrategy strategy;

    private MockMvcTester mvc;
    private OrganizationEntity owner;
    private OrganizationEntity other;
    private String ownerAdminToken;
    private AiConfigEntity config;
    private Logger lookupLogger;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void captureLog() {
        lookupLogger = (Logger) LoggerFactory.getLogger(LOOKUP_LOGGER);
        logAppender = new ListAppender<>();
        logAppender.start();
        lookupLogger.addAppender(logAppender);
    }

    @AfterEach
    void releaseLog() {
        lookupLogger.detachAppender(logAppender);
        logAppender.stop();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());
        owner = saveOrganization("owner");
        other = saveOrganization("other");
        ownerAdminToken = jwtService.generateAccessToken(view(saveUser(owner, UserRoleType.ADMIN)));
        config = saveAiConfig(owner);
        // A provider that answers LOW, so a test that still reaches it does not fail on a null result.
        when(strategy.analyze(any(), any(), any(), any(), any(), any())).thenReturn(lowRisk());
        when(strategy.analyze(any(), any(), any(), any(), any())).thenReturn(lowRisk());
    }

    // ── in_use_count ────────────────────────────────────────────────────────────────────────────

    @Test
    void theListDoesNotCountADatasourceOfAnotherOrganization() {
        saveDatasource(other, config.getId());

        var response = get(CONFIGS);

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.length()").asNumber().isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$[0].id").asString()
                .isEqualTo(config.getId().toString());
        assertThat(response).bodyJson().extractingPath("$[0].in_use_count").asNumber().isEqualTo(0);
    }

    @Test
    void aSingleConfigurationDoesNotCountADatasourceOfAnotherOrganization() {
        saveDatasource(other, config.getId());

        var response = get(CONFIGS + "/" + config.getId());

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.in_use_count").asNumber().isEqualTo(0);
    }

    @Test
    void anUpdateDoesNotCountADatasourceOfAnotherOrganization() {
        saveDatasource(other, config.getId());

        var response = mvc.put().uri(CONFIGS + "/" + config.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAdminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"timeout_ms\":45000}")
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.timeout_ms").asNumber().isEqualTo(45000);
        assertThat(response).bodyJson().extractingPath("$.in_use_count").asNumber().isEqualTo(0);
    }

    @Test
    void datasourcesOfTheOwnersOrganizationAreCountedAndNoOthers() {
        saveDatasource(owner, config.getId());
        saveDatasource(owner, config.getId());
        saveDatasource(other, config.getId());

        var response = get(CONFIGS);

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$[0].in_use_count").asNumber().isEqualTo(2);
    }

    // ── DELETE ──────────────────────────────────────────────────────────────────────────────────

    /** The guard itself is unchanged: a datasource of the owner's organization still blocks. */
    @Test
    void aDatasourceOfTheOwnersOrganizationBlocksTheDelete() {
        var own = saveDatasource(owner, config.getId());

        var response = delete(CONFIGS + "/" + config.getId());

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("AI_CONFIG_IN_USE");
        assertThat(response).bodyJson().extractingPath("$.boundDatasources[0].id").asString()
                .isEqualTo(own.getId().toString());
        assertThat(get(CONFIGS)).bodyJson().extractingPath("$[0].in_use_count").asNumber()
                .isEqualTo(1);
        assertThat(aiConfigRepository.findById(config.getId())).isPresent();
    }

    @Test
    void theOwnerDeletesAConfigurationThatOnlyAnotherOrganizationsDatasourceCarries() {
        var datasource = saveDatasource(other, config.getId());

        var response = delete(CONFIGS + "/" + config.getId());

        assertThat(response).hasStatus(204);
        assertThat(aiConfigRepository.findById(config.getId())).isEmpty();
        // datasources.ai_config_id is ON DELETE SET NULL: the row stays and loses the id.
        var stored = datasourceRepository.findById(datasource.getId()).orElseThrow();
        assertThat(stored.getAiConfigId()).isNull();
        assertThat(stored.isAiAnalysisEnabled()).isTrue();
        assertThat(stored.isActive()).isTrue();
    }

    @Test
    void theDeleteConflictNamesOnlyDatasourcesOfTheOwnersOrganization() throws Exception {
        var own = saveDatasource(owner, config.getId());
        var foreign = saveDatasource(other, config.getId());

        var response = delete(CONFIGS + "/" + config.getId());

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("AI_CONFIG_IN_USE");
        assertThat(response).bodyJson().extractingPath("$.boundDatasources.length()").asNumber()
                .isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.boundDatasources[0].id").asString()
                .isEqualTo(own.getId().toString());
        assertThat(response).bodyJson().extractingPath("$.boundDatasources[0].name").asString()
                .isEqualTo(own.getName());
        assertThat(response.getResponse().getContentAsString())
                .doesNotContain(foreign.getId().toString())
                .doesNotContain(foreign.getName());
        assertThat(aiConfigRepository.findById(config.getId())).isPresent();
        assertThat(datasourceRepository.findById(foreign.getId()).orElseThrow().getAiConfigId())
                .isEqualTo(config.getId());
    }

    // ── The record of what a delete clears ──────────────────────────────────────────────────────

    /**
     * The database clears the id and no audit row names the datasource, so the server log is the
     * only record of which datasources carried it. Ids only: a name belongs to its organization.
     */
    @Test
    void theServerLogNamesEveryDatasourceTheDeleteClears() {
        var third = saveOrganization("third");
        var first = saveDatasource(other, config.getId());
        var second = saveDatasource(third, config.getId());
        var boundElsewhere = saveDatasource(other, saveAiConfig(other).getId());
        var unbound = saveDatasource(other, null);

        assertThat(delete(CONFIGS + "/" + config.getId())).hasStatus(204);

        // One line a datasource, and nothing else of the other organizations in any of them.
        assertThat(warningsAbout(config.getId())).hasSize(2)
                .allSatisfy(line -> assertThat(line)
                        .startsWith("Deleting AI configuration " + config.getId() + " of organization "
                                + owner.getId())
                        .doesNotContain(boundElsewhere.getId().toString(), unbound.getId().toString())
                        .doesNotContain(first.getName(), second.getName()))
                .anySatisfy(line -> assertThat(line)
                        .contains("datasource " + first.getId() + " of organization " + other.getId()))
                .anySatisfy(line -> assertThat(line)
                        .contains("datasource " + second.getId() + " of organization " + third.getId()));
        assertThat(datasourceRepository.findById(first.getId()).orElseThrow().getAiConfigId())
                .isNull();
        assertThat(datasourceRepository.findById(second.getId()).orElseThrow().getAiConfigId())
                .isNull();
        assertThat(datasourceRepository.findById(boundElsewhere.getId()).orElseThrow().getAiConfigId())
                .isNotNull();
    }

    /** A refused delete clears nothing, so there is nothing to record. */
    @Test
    void aRefusedDeleteIsNotReportedInTheServerLog() {
        saveDatasource(owner, config.getId());
        saveDatasource(other, config.getId());

        assertThat(delete(CONFIGS + "/" + config.getId())).hasStatus(409);

        assertThat(warningsAbout(config.getId())).isEmpty();
    }

    /** Neither does a read: counting uses never looks outside the organization. */
    @Test
    void readingAConfigurationIsNotReportedInTheServerLog() {
        saveDatasource(other, config.getId());

        assertThat(get(CONFIGS)).hasStatus(200);
        assertThat(get(CONFIGS + "/" + config.getId())).hasStatus(200);

        assertThat(warningsAbout(config.getId())).isEmpty();
    }

    @Test
    void aDeleteThatClearsNothingIsNotReportedInTheServerLog() {
        saveDatasource(other, saveAiConfig(other).getId());

        assertThat(delete(CONFIGS + "/" + config.getId())).hasStatus(204);

        assertThat(warningsAbout(config.getId())).isEmpty();
    }

    // ── What the delete leaves behind ───────────────────────────────────────────────────────────

    /** AI on and no configuration: the analysis is recorded as failed and a person decides. */
    @Test
    void aQueryOnTheOtherOrganizationsDatasourceGoesToReviewOnceTheConfigurationIsDeleted() {
        var datasource = saveDatasource(other, config.getId());
        var submitter = saveUser(other, UserRoleType.ANALYST);
        assertThat(delete(CONFIGS + "/" + config.getId())).hasStatus(204);

        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasourceRepository.findById(datasource.getId()).orElseThrow());
        query.setSubmittedBy(submitter);
        query.setSqlText("DELETE FROM users WHERE id = 1");
        query.setQueryType(QueryType.DELETE);
        query.setStatus(QueryStatus.PENDING_AI);
        queryRequestRepository.save(query);

        // The analysis listener runs after commit, so the event needs a transaction to commit.
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> eventPublisher.publishEvent(new QuerySubmittedEvent(query.getId())));

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(queryRequestRepository.findById(query.getId()).orElseThrow().getStatus())
                        .isEqualTo(QueryStatus.PENDING_REVIEW));
        // The provider mock answers LOW, so a failed CRITICAL row is one no provider produced.
        var analysis = aiAnalysisRepository.findByQueryRequest_Id(query.getId()).orElseThrow();
        assertThat(analysis.isFailed()).isTrue();
        assertThat(analysis.getRiskLevel()).isEqualTo(RiskLevel.CRITICAL);
    }

    /** AI on and nothing bound is refused on every save, so its own admin has to repair it. */
    @Test
    void theOtherOrganizationsDatasourceIsSavedAgainOnlyOnceItsBindingIsRepaired() {
        var datasource = saveDatasource(other, config.getId());
        var otherAdminToken = jwtService.generateAccessToken(view(saveUser(other, UserRoleType.ADMIN)));
        // While the id is still there, a save that does not name it goes through.
        assertThat(putDatasource(otherAdminToken, datasource.getId(), "{\"max_rows_per_query\":400}"))
                .hasStatus(200);
        assertThat(delete(CONFIGS + "/" + config.getId())).hasStatus(204);

        var unrelated = putDatasource(otherAdminToken, datasource.getId(),
                "{\"max_rows_per_query\":500}");

        assertThat(unrelated).hasStatus(422);
        assertThat(unrelated).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("AI_CONFIG_REQUIRED");

        var repaired = putDatasource(otherAdminToken, datasource.getId(),
                "{\"max_rows_per_query\":500,\"ai_analysis_enabled\":false}");

        assertThat(repaired).hasStatus(200);
        var stored = datasourceRepository.findById(datasource.getId()).orElseThrow();
        assertThat(stored.getMaxRowsPerQuery()).isEqualTo(500);
        assertThat(stored.isAiAnalysisEnabled()).isFalse();
    }

    /** Refused before, not configured after: a different answer, and still no draft. */
    @Test
    void textToSqlOnTheOtherOrganizationsDatasourceChangesItsAnswerOnly() {
        var datasource = saveDatasource(other, config.getId(), true);
        var otherAdminToken = jwtService.generateAccessToken(view(saveUser(other, UserRoleType.ADMIN)));
        var body = "{\"datasource_id\":\"%s\",\"prompt\":\"list the users\"}"
                .formatted(datasource.getId());

        var refused = generateSql(otherAdminToken, body);

        assertThat(refused).hasStatus(409);
        assertThat(refused).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("AI_NOT_CONFIGURED");

        assertThat(delete(CONFIGS + "/" + config.getId())).hasStatus(204);
        var notConfigured = generateSql(otherAdminToken, body);

        assertThat(notConfigured).hasStatus(400);
        assertThat(notConfigured).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("TEXT_TO_SQL_NOT_CONFIGURED");
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────────

    /** What the in-use lookup warned of, kept to the lines that name the configuration. */
    private List<String> warningsAbout(UUID aiConfigId) {
        return logAppender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains(aiConfigId.toString()))
                .toList();
    }

    private MvcTestResult generateSql(String token, String body) {
        return mvc.post().uri("/api/v1/queries/generate-sql")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult putDatasource(String token, UUID datasourceId, String body) {
        return mvc.put().uri("/api/v1/datasources/" + datasourceId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult get(String uri) {
        return mvc.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAdminToken)
                .exchange();
    }

    private MvcTestResult delete(String uri) {
        return mvc.delete().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerAdminToken)
                .exchange();
    }

    private static AiAnalysisResult lowRisk() {
        return new AiAnalysisResult(5, RiskLevel.LOW, "Looks harmless", List.of(), false, 1L,
                AiProviderType.ANTHROPIC, "in-use-test-model", 10, 5, List.of());
    }

    private OrganizationEntity saveOrganization(String label) {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName(label + "-" + organization.getId());
        organization.setSlug(label + "-" + organization.getId());
        return organizationRepository.save(organization);
    }

    private UserEntity saveUser(OrganizationEntity organization, UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("in-use-" + user.getId() + "@example.com");
        user.setDisplayName("In use");
        user.setPasswordHash("hash");
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private AiConfigEntity saveAiConfig(OrganizationEntity organization) {
        var entity = new AiConfigEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organization.getId());
        entity.setName("config-" + entity.getId());
        entity.setProvider(AiProviderType.ANTHROPIC);
        entity.setModel("in-use-test-model");
        entity.setApiKeyEncrypted(encryptionService.encrypt("sk-test"));
        return aiConfigRepository.save(entity);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity organization, UUID aiConfigId) {
        return saveDatasource(organization, aiConfigId, false);
    }

    /** Named apart from its id, so a response can be searched for either. */
    private DatasourceEntity saveDatasource(OrganizationEntity organization, UUID aiConfigId,
                                            boolean textToSql) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("ds-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("appdb");
        datasource.setUsername("svc");
        datasource.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(true);
        datasource.setTextToSqlEnabled(textToSql);
        datasource.setAiConfigId(aiConfigId);
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }

    private static UserView view(UserEntity user) {
        return new UserView(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
                user.getOrganization().getId(), user.isActive(), user.getAuthProvider(),
                user.getPasswordHash(), user.getLastLoginAt(), user.getPreferredLanguage(),
                user.isTotpEnabled(), user.getCreatedAt());
    }
}
