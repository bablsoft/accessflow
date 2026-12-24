package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.QueryRequestEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.QueryRequestRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A row cap that is not a multiple of the walks' 500-row page still yields the first rows of the
 * list, each once. Every query has its own creation time, so the list order has no ties.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryWalkLastPageIntegrationTest {

    private static final int ROWS = 1_100;
    private static final int MAX_ROWS = 701;
    private static final Instant NEWEST = Instant.parse("2026-01-02T00:00:00Z");

    @Autowired QueryRequestLookupService queryRequestLookupService;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private QueryListFilter filter;
    private List<UUID> newestFirst;

    @BeforeEach
    void setUp() {
        cleanup();
        var organization = saveOrganization();
        var submitter = saveUser(organization);
        var datasource = saveDatasource(organization);
        filter = new QueryListFilter(organization.getId(), null, null, null, null, null, null, null);
        newestFirst = saveQueries(datasource, submitter);
    }

    @AfterEach
    void cleanup() {
        queryRequestRepository.deleteAllInBatch();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void theListWalkEmitsTheFirstMaxRowsOnce() {
        var ids = new ArrayList<UUID>();

        queryRequestLookupService.streamForOrganization(filter, MAX_ROWS, row -> ids.add(row.id()));

        assertThat(ids).doesNotHaveDuplicates()
                .containsExactlyElementsOf(newestFirst.subList(0, MAX_ROWS));
    }

    @Test
    void theCorpusWalkEmitsTheFirstMaxRowsOnce() {
        var ids = new ArrayList<UUID>();

        var scanned = queryRequestLookupService.streamCorpusForOrganization(
                filter, MAX_ROWS, row -> ids.add(row.id()));

        assertThat(scanned).isEqualTo(MAX_ROWS);
        assertThat(ids).doesNotHaveDuplicates()
                .containsExactlyElementsOf(newestFirst.subList(0, MAX_ROWS));
    }

    /** Creates the queries one second apart and returns their ids newest first. */
    private List<UUID> saveQueries(DatasourceEntity datasource, UserEntity submitter) {
        var ids = queryRequestRepository.saveAll(IntStream.range(0, ROWS)
                        .mapToObj(i -> query(datasource, submitter)).toList())
                .stream().map(QueryRequestEntity::getId).toList();
        jdbcTemplate.batchUpdate("UPDATE query_requests SET created_at = ? WHERE id = ?",
                IntStream.range(0, ROWS)
                        .mapToObj(i -> new Object[] {Timestamp.from(NEWEST.minusSeconds(i)), ids.get(i)})
                        .toList());
        return ids;
    }

    private static QueryRequestEntity query(DatasourceEntity datasource, UserEntity submitter) {
        var query = new QueryRequestEntity();
        query.setId(UUID.randomUUID());
        query.setDatasource(datasource);
        query.setSubmittedBy(submitter);
        query.setSqlText("SELECT 1");
        query.setQueryType(QueryType.SELECT);
        query.setStatus(QueryStatus.EXECUTED);
        return query;
    }

    private OrganizationEntity saveOrganization() {
        var organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        organization.setName("Primary");
        organization.setSlug("primary-" + UUID.randomUUID());
        return organizationRepository.save(organization);
    }

    private UserEntity saveUser(OrganizationEntity organization) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("submitter-" + UUID.randomUUID() + "@example.com");
        user.setDisplayName("Submitter");
        user.setPasswordHash("hash");
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(organization);
        return userRepository.save(user);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity organization) {
        var datasource = new DatasourceEntity();
        datasource.setId(UUID.randomUUID());
        datasource.setOrganization(organization);
        datasource.setName("DS-" + UUID.randomUUID());
        datasource.setDbType(DbType.POSTGRESQL);
        datasource.setHost("nope.invalid");
        datasource.setPort(65000);
        datasource.setDatabaseName("db");
        datasource.setUsername("u");
        datasource.setPasswordEncrypted(encryptionService.encrypt("p"));
        datasource.setSslMode(SslMode.DISABLE);
        datasource.setConnectionPoolSize(5);
        datasource.setMaxRowsPerQuery(1000);
        datasource.setRequireReviewReads(false);
        datasource.setRequireReviewWrites(true);
        datasource.setAiAnalysisEnabled(true);
        datasource.setActive(true);
        return datasourceRepository.save(datasource);
    }
}
