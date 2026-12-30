package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.QueryCorpusRow;
import com.bablsoft.accessflow.core.api.QueryListFilter;
import com.bablsoft.accessflow.core.api.QueryListItemView;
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
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Queries created at the same instant keep one order across pages, for {@code GET /queries} and for
 * the page-by-page walks behind the CSV export and the policy simulations.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class QueryListOrderIntegrationTest {

    /** More than two of the walks' 500-row pages. */
    private static final int ROWS = 1_100;
    private static final Instant SHARED = Instant.parse("2026-01-02T00:00:00Z");

    @Autowired QueryRequestLookupService queryRequestLookupService;
    @Autowired QueryRequestRepository queryRequestRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired JdbcTemplate jdbcTemplate;

    private QueryListFilter filter;
    private List<UUID> expected;

    @BeforeEach
    void setUp() {
        cleanup();
        var organization = saveOrganization();
        var submitter = saveUser(organization);
        var datasource = saveDatasource(organization);
        filter = new QueryListFilter(organization.getId(), null, null, null, null, null, null, null);
        expected = saveQueries(datasource, submitter);
    }

    @AfterEach
    void cleanup() {
        queryRequestRepository.deleteAllInBatch();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();
    }

    @Test
    void theListPagesNewestFirstThenById() {
        var ids = new ArrayList<UUID>();
        int page = 0;
        int totalPages;
        do {
            var result = queryRequestLookupService.findForOrganization(filter, PageRequest.of(page++, 100));
            result.content().stream().map(QueryListItemView::id).forEach(ids::add);
            totalPages = result.totalPages();
        } while (page < totalPages);

        assertThat(ids).containsExactlyElementsOf(expected);
    }

    @Test
    void theCsvExportWalkEmitsEveryRowOnceNewestFirstThenById() {
        var ids = new ArrayList<UUID>();

        queryRequestLookupService.streamForOrganization(filter, 50_000, row -> ids.add(row.id()));

        assertThat(ids).containsExactlyElementsOf(expected);
    }

    @Test
    void theCorpusWalkEmitsEveryRowOnceNewestFirstThenById() {
        var rows = new ArrayList<QueryCorpusRow>();

        var scanned = queryRequestLookupService.streamCorpusForOrganization(filter, 50_000, rows::add);

        assertThat(scanned).isEqualTo(ROWS);
        assertThat(rows).extracting(QueryCorpusRow::id).containsExactlyElementsOf(expected);
    }

    @Test
    void theRunsOfASeriesFillTheNewestPageUnlessLeftOut() {
        var series = expected.getLast();
        var waiting = expected.get(ROWS - 2);
        jdbcTemplate.update("UPDATE query_requests SET recurring_parent_id = ? WHERE id NOT IN (?, ?)",
                series, series, waiting);
        var newest50 = PageRequest.of(0, 50);
        var withoutRuns = new QueryListFilter(filter.organizationId(), null, null, null, null, null, null, null,
                null, true);

        var all = queryRequestLookupService.findForOrganization(filter, newest50);
        var filtered = queryRequestLookupService.findForOrganization(withoutRuns, newest50);
        var exported = new ArrayList<UUID>();
        queryRequestLookupService.streamForOrganization(withoutRuns, 50_000, row -> exported.add(row.id()));

        assertThat(all.totalElements()).isEqualTo(ROWS);
        assertThat(all.content()).extracting(QueryListItemView::id).doesNotContain(waiting, series);
        assertThat(filtered.totalElements()).isEqualTo(2);
        assertThat(filtered.content()).extracting(QueryListItemView::id)
                .containsExactly(waiting, series);
        assertThat(exported).containsExactly(waiting, series);
    }

    /** One newest row, one oldest, all others created at the same instant; returned in list order. */
    private List<UUID> saveQueries(DatasourceEntity datasource, UserEntity submitter) {
        var ids = new ArrayList<>(queryRequestRepository.saveAll(IntStream.range(0, ROWS)
                .mapToObj(i -> query(datasource, submitter)).toList())
                .stream().map(QueryRequestEntity::getId).toList());
        var newest = ids.removeLast();
        var oldest = ids.removeLast();
        jdbcTemplate.update("UPDATE query_requests SET created_at = ?", Timestamp.from(SHARED));
        setCreatedAt(newest, SHARED.plusSeconds(60));
        setCreatedAt(oldest, SHARED.minusSeconds(60));
        // PostgreSQL orders a uuid by its bytes, which is the order of its text form.
        ids.sort(Comparator.comparing(UUID::toString));
        ids.addFirst(newest);
        ids.addLast(oldest);
        return ids;
    }

    private void setCreatedAt(UUID id, Instant createdAt) {
        jdbcTemplate.update("UPDATE query_requests SET created_at = ? WHERE id = ?", Timestamp.from(createdAt), id);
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
