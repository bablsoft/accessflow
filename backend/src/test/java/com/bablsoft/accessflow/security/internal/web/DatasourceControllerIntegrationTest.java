package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.MysqlDriverCacheTestcontainersConfig;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.ResultColumn;
import com.bablsoft.accessflow.core.api.SelectExecutionResult;
import com.bablsoft.accessflow.core.api.SslMode;
import com.bablsoft.accessflow.core.api.TableNotFoundException;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.proxy.api.SampleDataService;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.bablsoft.accessflow.security.internal.jwt.JwtService;
import java.sql.Timestamp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest
@ImportTestcontainers({TestcontainersConfig.class, MysqlDriverCacheTestcontainersConfig.class})
class DatasourceControllerIntegrationTest {

    @Autowired WebApplicationContext context;
    @Autowired UserRepository userRepository;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceAdminService datasourceAdminService;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceGroupPermissionRepository
            groupPermissionRepository;
    @Autowired com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository userGroupRepository;
    @Autowired com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository
            membershipRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JwtService jwtService;
    @Autowired CredentialEncryptionService encryptionService;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @MockitoBean SampleDataService sampleDataService;

    private MockMvcTester mvc;
    private OrganizationEntity primaryOrg;
    private OrganizationEntity otherOrg;
    private UserEntity admin;
    private UserEntity analyst;
    private UserEntity stranger;
    private String adminToken;
    private String analystToken;

    @AfterEach
    void cleanup() {
        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());

        permissionRepository.deleteAll();
        datasourceRepository.deleteAll();
        userRepository.deleteAll();
        organizationRepository.deleteAll();

        primaryOrg = saveOrg("Primary", "primary");
        otherOrg = saveOrg("Other", "other");

        admin = saveUser(primaryOrg, "admin@example.com", "Admin", UserRoleType.ADMIN);
        analyst = saveUser(primaryOrg, "analyst@example.com", "Analyst", UserRoleType.ANALYST);
        stranger = saveUser(otherOrg, "stranger@example.com", "Stranger", UserRoleType.ADMIN);

        adminToken = generateToken(admin);
        analystToken = generateToken(analyst);
    }

    @Test
    void createDatasourceReturns201AndPersistsEncryptedPassword() throws Exception {
        var result = mvc.post().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "name": "Production",
                          "db_type": "POSTGRESQL",
                          "host": "db.example.com",
                          "port": 5432,
                          "database_name": "appdb",
                          "username": "svc",
                          "password": "super-secret-pw",
                          "ssl_mode": "REQUIRE",
                          "connection_pool_size": 12,
                          "max_rows_per_query": 500,
                          "require_review_reads": false,
                          "require_review_writes": true,
                          "ai_analysis_enabled": false
                        }
                        """)
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
                .contains("/api/v1/datasources/");
        assertThat(result).bodyJson().extractingPath("$.name").asString().isEqualTo("Production");
        assertThat(result).bodyJson().extractingPath("$.db_type").asString()
                .isEqualTo("POSTGRESQL");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("super-secret-pw");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("password");

        var saved = datasourceRepository.findAllByOrganization_Id(primaryOrg.getId()).get(0);
        assertThat(saved.getPasswordEncrypted()).isNotEqualTo("super-secret-pw");
        assertThat(encryptionService.decrypt(saved.getPasswordEncrypted()))
                .isEqualTo("super-secret-pw");
        // #861: environment is optional — absent stays unset (and null is omitted from the JSON).
        assertThat(result).bodyJson().doesNotHavePath("$.environment");
        assertThat(saved.getEnvironment()).isNull();
    }

    /** Both flags do nothing, but older clients and Terraform providers compare what they read back. */
    @Test
    void theDeprecatedReviewFlagsAreStillStoredAndReturned() {
        var created = mvc.post().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "name": "Legacy client",
                          "db_type": "POSTGRESQL",
                          "host": "db.example.com",
                          "port": 5432,
                          "database_name": "appdb",
                          "username": "svc",
                          "password": "pw",
                          "ssl_mode": "REQUIRE",
                          "require_review_reads": true,
                          "require_review_writes": false,
                          "ai_analysis_enabled": false
                        }
                        """)
                .exchange();

        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.require_review_reads").isEqualTo(true);
        assertThat(created).bodyJson().extractingPath("$.require_review_writes").isEqualTo(false);

        var saved = datasourceRepository.findAllByOrganization_Id(primaryOrg.getId()).get(0);
        var updated = mvc.put().uri("/api/v1/datasources/" + saved.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"require_review_writes": true}
                        """)
                .exchange();

        assertThat(updated).hasStatus(200);
        assertThat(updated).bodyJson().extractingPath("$.require_review_reads").isEqualTo(true);
        assertThat(updated).bodyJson().extractingPath("$.require_review_writes").isEqualTo(true);
    }

    @Test
    void createDatasourceWithEnvironmentRoundTripsIt() {
        var result = mvc.post().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                          "name": "Staging",
                          "db_type": "POSTGRESQL",
                          "host": "db.example.com",
                          "port": 5432,
                          "database_name": "appdb",
                          "username": "svc",
                          "password": "pw",
                          "ssl_mode": "REQUIRE",
                          "ai_analysis_enabled": false,
                          "environment": "STAGING"
                        }
                        """)
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.environment").asString().isEqualTo("STAGING");
        var saved = datasourceRepository.findAllByOrganization_Id(primaryOrg.getId()).get(0);
        assertThat(saved.getEnvironment()).isEqualTo(DatasourceEnvironment.STAGING);
    }

    @Test
    void createDatasourceWithDuplicateNameReturns409() {
        saveDatasource(primaryOrg, "Production");

        var result = mvc.post().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Production","db_type":"POSTGRESQL","host":"h","port":5432,
                         "database_name":"d","username":"u","password":"p","ssl_mode":"DISABLE"}
                        """)
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_NAME_ALREADY_EXISTS");
    }

    @Test
    void createDatasourceWithInvalidBodyReturns400() {
        var result = mvc.post().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"","db_type":"POSTGRESQL","host":"h","port":99999,
                         "database_name":"d","username":"u","password":"p","ssl_mode":"DISABLE"}
                        """)
                .exchange();

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void createDatasourceByAnalystReturns403() {
        var result = mvc.post().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"X","db_type":"POSTGRESQL","host":"h","port":5432,
                         "database_name":"d","username":"u","password":"p","ssl_mode":"DISABLE"}
                        """)
                .exchange();

        assertThat(result).hasStatus(403);
    }

    @Test
    void createDatasourceWithoutTokenReturns401() {
        var result = mvc.post().uri("/api/v1/datasources")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .exchange();

        assertThat(result).hasStatus(401);
    }

    @Test
    void sampleRowsReturnsMaskedRows() {
        var ds = saveDatasource(primaryOrg, "DS");
        var result = new SelectExecutionResult(
                List.of(new ResultColumn("id", java.sql.Types.OTHER, "uuid", false),
                        new ResultColumn("email", java.sql.Types.VARCHAR, "varchar", true)),
                List.of(List.of("1", "***")), 1, false, Duration.ofMillis(7));
        when(sampleDataService.sample(eq(ds.getId()), eq(primaryOrg.getId()), eq(admin.getId()),
                anyBoolean(), eq("public"), eq("users"), eq(50))).thenReturn(result);

        var response = mvc.get().uri("/api/v1/datasources/{id}/sample-rows?schema=public&table=users",
                        ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(response).hasStatus(200);
        assertThat(response).bodyJson().extractingPath("$.row_count").isEqualTo(1);
        assertThat(response).bodyJson().extractingPath("$.duration_ms").isEqualTo(7);
        assertThat(response).bodyJson().extractingPath("$.columns[1].restricted").isEqualTo(true);
        assertThat(response).bodyJson().extractingPath("$.rows[0][1]").asString().isEqualTo("***");
    }

    @Test
    void sampleRowsForUnknownTableReturns404() {
        var ds = saveDatasource(primaryOrg, "DS");
        when(sampleDataService.sample(any(), any(), any(), anyBoolean(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt()))
                .thenThrow(new TableNotFoundException(ds.getId(), "ghosts"));

        var response = mvc.get().uri("/api/v1/datasources/{id}/sample-rows?table=ghosts", ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(response).hasStatus(404);
        assertThat(response).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("TABLE_NOT_FOUND");
    }

    @Test
    void sampleRowsWithOutOfRangeLimitReturns400() {
        var ds = saveDatasource(primaryOrg, "DS");

        var response = mvc.get().uri("/api/v1/datasources/{id}/sample-rows?table=users&limit=9999",
                        ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(response).hasStatus(400);
        verify(sampleDataService, never()).sample(any(), any(), any(), anyBoolean(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void sampleRowsWithoutTokenReturns401() {
        var ds = saveDatasource(primaryOrg, "DS");

        var response = mvc.get().uri("/api/v1/datasources/{id}/sample-rows?table=users", ds.getId())
                .exchange();

        assertThat(response).hasStatus(401);
    }

    @Test
    void secretProvidersReturnsEmptyListWhenNoProviderEnabled() {
        var result = mvc.get().uri("/api/v1/datasources/secret-providers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.providers").asArray().isEmpty();
    }

    @Test
    void secretProvidersByAnalystReturns403() {
        var result = mvc.get().uri("/api/v1/datasources/secret-providers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(result).hasStatus(403);
    }

    @Test
    void listTypesReturnsCatalogForAllSupportedDbTypes() {
        var result = mvc.get().uri("/api/v1/datasources/types")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        // Five first-class SQL dialects + MongoDB, Couchbase, Redis, Cassandra, ScyllaDB,
        // Elasticsearch, OpenSearch, DynamoDB, Neo4j, Snowflake, BigQuery, and Databricks
        // (on-demand native engine plugins) plus the ClickHouse connector (source=connector,
        // code=CUSTOM) from the declarative connector catalog.
        assertThat(result).bodyJson().extractingPath("$.types[*].code").asArray()
                .containsExactlyInAnyOrder("POSTGRESQL", "MYSQL", "MARIADB", "ORACLE", "MSSQL",
                        "CUSTOM", "MONGODB", "COUCHBASE", "REDIS", "CASSANDRA", "SCYLLADB",
                        "ELASTICSEARCH", "OPENSEARCH", "DYNAMODB", "NEO4J", "SNOWFLAKE",
                        "BIGQUERY", "DATABRICKS");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='MONGODB')].category").asArray()
                .containsExactly("DOCUMENT");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='COUCHBASE')].category").asArray()
                .containsExactly("DOCUMENT");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='DYNAMODB')].category").asArray()
                .containsExactly("KEY_VALUE");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='NEO4J')].category").asArray()
                .containsExactly("GRAPH");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='SNOWFLAKE')].category").asArray()
                .containsExactly("WAREHOUSE");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='BIGQUERY')].category").asArray()
                .containsExactly("WAREHOUSE");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='DATABRICKS')].category").asArray()
                .containsExactly("WAREHOUSE");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.source=='connector')].connector_id").asArray()
                .containsExactly("clickhouse");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='POSTGRESQL')].driver_status").asArray()
                .containsExactly("READY");
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='POSTGRESQL')].default_port").asArray()
                .containsExactly(5432);
        assertThat(result).bodyJson()
                .extractingPath("$.types[?(@.code=='POSTGRESQL')].jdbc_url_template").asArray()
                .containsExactly("jdbc:postgresql://{host}:{port}/{database_name}");
    }

    @Test
    void listDatasourcesAsAdminReturnsAllInOrg() {
        saveDatasource(primaryOrg, "DS-A");
        saveDatasource(primaryOrg, "DS-B");
        saveDatasource(otherOrg, "DS-other");

        var result = mvc.get().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.content[*].name").asArray()
                .containsExactlyInAnyOrder("DS-A", "DS-B");
    }

    @Test
    void listDatasourcesAsAnalystReturnsOnlyPermittedOnes() {
        var visible = saveDatasource(primaryOrg, "Visible");
        saveDatasource(primaryOrg, "Hidden");
        savePermission(visible, analyst, admin, true, false, false);

        var result = mvc.get().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.content[*].name").asArray()
                .containsExactly("Visible");
    }

    @Test
    void listDatasourcesAsAnalystIncludesOnesVisibleViaGroupMembership() {
        var direct = saveDatasource(primaryOrg, "Direct");
        var viaGroup = saveDatasource(primaryOrg, "ViaGroup");
        saveDatasource(primaryOrg, "Hidden");
        savePermission(direct, analyst, admin, true, false, false);
        var group = saveGroup(primaryOrg, "Analysts");
        addToGroup(analyst, group);
        saveGroupPermission(viaGroup, group, admin);

        var result = mvc.get().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.content[*].name").asArray()
                .containsExactlyInAnyOrder("Direct", "ViaGroup");
    }

    @Test
    void listDatasourcesPagesNewestFirstThenByIdForAdmins() {
        var expected = saveDatasourcesSharingACreationTime();

        assertThat(pagedNames(adminToken, "")).containsExactlyElementsOf(expected);
        assertThat(pagedNames(adminToken, "&sort=name,asc")).isSorted().hasSameSizeAs(expected);
    }

    @Test
    void listDatasourcesPagesNewestFirstThenByIdForNonAdmins() {
        var expected = saveDatasourcesSharingACreationTime();
        datasourceRepository.findAllByOrganization_Id(primaryOrg.getId())
                .forEach(ds -> savePermission(ds, analyst, admin, true, false, false));

        assertThat(pagedNames(analystToken, "")).containsExactlyElementsOf(expected);
        assertThat(pagedNames(analystToken, "&sort=name,asc")).isSorted().hasSameSizeAs(expected);
    }

    @Test
    void listsNarrowedToGivenDatasourcesPageNewestFirstThenById() {
        var expected = saveDatasourcesSharingACreationTime();
        var all = datasourceRepository.findAllByOrganization_Id(primaryOrg.getId());
        all.forEach(ds -> savePermission(ds, analyst, admin, true, false, false));
        var ids = all.stream().map(DatasourceEntity::getId).collect(Collectors.toSet());

        var forAdmin = new ArrayList<String>();
        var forUser = new ArrayList<String>();
        for (int page = 0; page < 4; page++) {
            var request = PageRequest.of(page, 2);
            datasourceAdminService.listForAdmin(primaryOrg.getId(), ids, request).content()
                    .forEach(view -> forAdmin.add(view.name()));
            datasourceAdminService.listForUser(primaryOrg.getId(), analyst.getId(), ids, request).content()
                    .forEach(view -> forUser.add(view.name()));
        }

        assertThat(forAdmin).containsExactlyElementsOf(expected);
        assertThat(forUser).containsExactlyElementsOf(expected);
    }

    /**
     * One newest and one oldest datasource around five created at the same instant. Returns the
     * names in the expected default order; the rows are written in the reverse of it, so heap
     * order never passes for the default order.
     */
    private List<String> saveDatasourcesSharingACreationTime() {
        var shared = Instant.parse("2026-01-02T00:00:00Z");
        var expected = new ArrayList<DatasourceEntity>();
        for (int i = 0; i < 5; i++) {
            expected.add(saveDatasource(primaryOrg, "Shared-" + i));
        }
        // PostgreSQL orders a uuid by its bytes, which is the order of its text form.
        expected.sort(Comparator.comparing(ds -> ds.getId().toString()));
        expected.addFirst(saveDatasource(primaryOrg, "A-newest"));
        expected.addLast(saveDatasource(primaryOrg, "B-oldest"));
        for (int i = expected.size() - 1; i >= 0; i--) {
            var createdAt = i == 0 ? shared.plusSeconds(60)
                    : i == expected.size() - 1 ? shared.minusSeconds(60) : shared;
            jdbcTemplate.update("UPDATE datasources SET created_at = ? WHERE id = ?",
                    Timestamp.from(createdAt), expected.get(i).getId());
        }
        return expected.stream().map(DatasourceEntity::getName).toList();
    }

    private List<String> pagedNames(String token, String extraQuery) {
        var names = new ArrayList<String>();
        for (int page = 0; page < 4; page++) {
            var result = mvc.get().uri("/api/v1/datasources?size=2&page=" + page + extraQuery)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange();
            assertThat(result).hasStatus(200);
            assertThat(result).bodyJson().extractingPath("$.content[*].name").asArray()
                    .allSatisfy(name -> names.add((String) name));
        }
        return names;
    }

    @Test
    void getDatasourceByIdAsAnalystViaGroupMembershipReturnsView() {
        var ds = saveDatasource(primaryOrg, "ViaGroup");
        var group = saveGroup(primaryOrg, "Analysts");
        addToGroup(analyst, group);
        saveGroupPermission(ds, group, admin);

        var result = mvc.get().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.id").asString()
                .isEqualTo(ds.getId().toString());
    }

    @Test
    void getDatasourceByIdAsAdminReturnsView() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.get().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.id").asString()
                .isEqualTo(ds.getId().toString());
    }

    @Test
    void getDatasourceByIdAsAnalystWithoutPermissionReturns404() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.get().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(result).hasStatus(404);
    }

    @Test
    void getDatasourceFromOtherOrgReturns404() {
        var ds = saveDatasource(otherOrg, "OtherDS");

        var result = mvc.get().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(404);
    }

    // #1520: a credential embedded in a connection URL is never returned in clear text, and the
    // URLs are returned only to datasource managers.
    @Test
    void connectionUrlsAreOmittedForGranteesOnListAndSingleRead() throws Exception {
        var ds = saveLegacyCredentialUrlDatasource(primaryOrg, "Legacy");
        savePermission(ds, analyst, admin, true, false, false);

        var list = mvc.get().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();
        var single = mvc.get().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + analystToken)
                .exchange();

        assertThat(list).hasStatus(200);
        assertThat(list).bodyJson().doesNotHavePath("$.content[0].jdbc_url_override");
        assertThat(list).bodyJson().extractingPath("$.content[0].read_replicas").asArray().isEmpty();
        assertThat(single).hasStatus(200);
        assertThat(single).bodyJson().doesNotHavePath("$.jdbc_url_override");
        assertThat(single).bodyJson().extractingPath("$.read_replicas").asArray().isEmpty();
        assertThat(list.getResponse().getContentAsString()).doesNotContain("url-secret");
        assertThat(single.getResponse().getContentAsString()).doesNotContain("url-secret");
    }

    @Test
    void connectionUrlsAreMaskedForManagersOnListAndSingleRead() throws Exception {
        var ds = saveLegacyCredentialUrlDatasource(primaryOrg, "Legacy");

        var list = mvc.get().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        var single = mvc.get().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(list).hasStatus(200);
        assertThat(list).bodyJson().extractingPath("$.content[0].jdbc_url_override").asString()
                .isEqualTo("neo4j+s://svc:<redacted>@graph.example.com");
        assertThat(list).bodyJson().extractingPath("$.content[0].read_replicas[0].jdbc_url")
                .asString().isEqualTo("jdbc:postgresql://replica:5432/app?password=<redacted>");
        assertThat(single).bodyJson().extractingPath("$.jdbc_url_override").asString()
                .isEqualTo("neo4j+s://svc:<redacted>@graph.example.com");
        assertThat(single).bodyJson().extractingPath("$.read_replicas[0].jdbc_url").asString()
                .isEqualTo("jdbc:postgresql://replica:5432/app?password=<redacted>");
        assertThat(list.getResponse().getContentAsString()).doesNotContain("url-secret");
        assertThat(single.getResponse().getContentAsString()).doesNotContain("url-secret");
    }

    @Test
    void createDatasourceWithCredentialInUrlReturns422() {
        var result = mvc.post().uri("/api/v1/datasources")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Creds","db_type":"POSTGRESQL","host":"h","port":5432,
                         "database_name":"d","username":"u","password":"p","ssl_mode":"DISABLE",
                         "read_replicas":[{"jdbc_url":"jdbc:postgresql://r:5432/d?password=url-secret"}]}
                        """)
                .exchange();

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_URL_CONTAINS_CREDENTIALS");
        assertThat(result).bodyJson().extractingPath("$.field").asString()
                .isEqualTo("read_replicas[0].jdbc_url");
        assertThat(datasourceRepository.findAllByOrganization_Id(primaryOrg.getId())).isEmpty();
    }

    @Test
    void updateKeepsAStoredReplicaUrlEchoedInMaskedFormAndRefusesANewCredential() {
        var ds = saveDatasource(primaryOrg, "DS");
        var replica = new com.bablsoft.accessflow.core.internal.persistence.entity
                .DatasourceReadReplicaEntity();
        replica.setId(UUID.randomUUID());
        replica.setDatasource(ds);
        replica.setJdbcUrl("jdbc:postgresql://replica:5432/app?password=url-secret");
        replica.setPosition(0);
        ds.getReadReplicas().add(replica);
        datasourceRepository.save(ds);

        var echo = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"read_replicas\":[{\"id\":\"" + replica.getId()
                        + "\",\"jdbc_url\":\"jdbc:postgresql://replica:5432/app?password=<redacted>\"}]}")
                .exchange();
        assertThat(echo).hasStatus(200);
        assertThat(jdbcTemplate.queryForObject(
                "select jdbc_url from datasource_read_replicas where id = ?", String.class,
                replica.getId()))
                .isEqualTo("jdbc:postgresql://replica:5432/app?password=url-secret");

        var refused = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"read_replicas\":[{\"id\":\"" + replica.getId()
                        + "\",\"jdbc_url\":\"jdbc:postgresql://replica:5432/app?password=other\"}]}")
                .exchange();
        assertThat(refused).hasStatus(422);
        assertThat(refused).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_URL_CONTAINS_CREDENTIALS");
    }

    @Test
    void updateDatasourceAppliesPartialFields() {
        var ds = saveDatasource(primaryOrg, "DS");
        var oldEncrypted = ds.getPasswordEncrypted();

        var result = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"username":"other-user","connection_pool_size":42}
                        """)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.username").asString()
                .isEqualTo("other-user");
        assertThat(result).bodyJson().extractingPath("$.connection_pool_size").asNumber()
                .isEqualTo(42);
        var reloaded = datasourceRepository.findById(ds.getId()).orElseThrow();
        assertThat(reloaded.getPasswordEncrypted()).isEqualTo(oldEncrypted);
    }

    @Test
    void updateDoesNotSendTheStoredPasswordToANewHost() {
        var ds = saveDatasource(primaryOrg, "DS");
        var oldHost = ds.getHost();
        var oldEncrypted = ds.getPasswordEncrypted();

        var refused = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"host":"new-host","connection_pool_size":42}
                        """)
                .exchange();

        assertThat(refused).hasStatus(422);
        assertThat(refused).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_SECRET_REQUIRED");
        assertThat(refused).bodyJson().extractingPath("$.field").asString().isEqualTo("password");
        // Nothing of the refused request is kept.
        var untouched = datasourceRepository.findById(ds.getId()).orElseThrow();
        assertThat(untouched.getHost()).isEqualTo(oldHost);
        assertThat(untouched.getConnectionPoolSize()).isNotEqualTo(42);
        assertThat(untouched.getPasswordEncrypted()).isEqualTo(oldEncrypted);

        var accepted = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"host":"new-host","password":"typed-again"}
                        """)
                .exchange();

        assertThat(accepted).hasStatus(200);
        assertThat(accepted).bodyJson().extractingPath("$.host").asString().isEqualTo("new-host");
    }

    @Test
    void updateDoesNotPutAReplicaOnTheDatasourcePasswordAtANewUrl() {
        var ds = saveDatasource(primaryOrg, "DS");

        var refused = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"read_replicas":[{"jdbc_url":"jdbc:postgresql://elsewhere:5432/app"}]}
                        """)
                .exchange();

        assertThat(refused).hasStatus(422);
        assertThat(refused).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_SECRET_REQUIRED");
        assertThat(refused).bodyJson().extractingPath("$.field").asString()
                .isEqualTo("read_replicas[0].password");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from datasource_read_replicas where datasource_id = ?",
                Integer.class, ds.getId())).isZero();

        var accepted = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"read_replicas":[{"jdbc_url":"jdbc:postgresql://elsewhere:5432/app",
                          "password":"its-own"}]}
                        """)
                .exchange();

        assertThat(accepted).hasStatus(200);
    }

    @Test
    void updateDatasourceSetsKeepsAndClearsTheEnvironment() {
        var ds = saveDatasource(primaryOrg, "DS");

        var set = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"environment":"PRODUCTION"}
                        """)
                .exchange();
        assertThat(set).hasStatus(200);
        assertThat(set).bodyJson().extractingPath("$.environment").asString().isEqualTo("PRODUCTION");
        assertThat(datasourceRepository.findById(ds.getId()).orElseThrow().getEnvironment())
                .isEqualTo(DatasourceEnvironment.PRODUCTION);

        // Omitting the field leaves it unchanged.
        var keep = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"connection_pool_size":11}
                        """)
                .exchange();
        assertThat(keep).hasStatus(200);
        assertThat(keep).bodyJson().extractingPath("$.environment").asString().isEqualTo("PRODUCTION");

        var clear = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"clear_environment":true}
                        """)
                .exchange();
        assertThat(clear).hasStatus(200);
        assertThat(clear).bodyJson().doesNotHavePath("$.environment");
        assertThat(datasourceRepository.findById(ds.getId()).orElseThrow().getEnvironment()).isNull();
    }

    @Test
    void updateDatasourceSetsKeepsAndClearsTheBytesScannedCapOnAWarehouse() {
        var ds = saveDatasource(primaryOrg, "WH");
        ds.setDbType(com.bablsoft.accessflow.core.api.DbType.BIGQUERY);
        datasourceRepository.save(ds);

        var set = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"max_bytes_scanned_per_query":1000000000000,"bytes_cap_missing_estimate":"REJECT"}
                        """)
                .exchange();
        assertThat(set).hasStatus(200);
        assertThat(set).bodyJson().extractingPath("$.max_bytes_scanned_per_query").asNumber()
                .isEqualTo(1_000_000_000_000L);
        assertThat(set).bodyJson().extractingPath("$.bytes_cap_missing_estimate").asString()
                .isEqualTo("REJECT");

        var keep = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"connection_pool_size":11}
                        """)
                .exchange();
        assertThat(keep).bodyJson().extractingPath("$.max_bytes_scanned_per_query").asNumber()
                .isEqualTo(1_000_000_000_000L);

        var clear = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"clear_max_bytes_scanned_per_query":true}
                        """)
                .exchange();
        assertThat(clear).hasStatus(200);
        assertThat(clear).bodyJson().doesNotHavePath("$.max_bytes_scanned_per_query");
    }

    @Test
    void aBytesScannedCapIsRefusedOnAnEngineWithoutABytesEstimateAndBelowOne() {
        var ds = saveDatasource(primaryOrg, "DS");

        var unsupported = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"max_bytes_scanned_per_query":5}
                        """)
                .exchange();
        assertThat(unsupported).hasStatus(422);
        assertThat(unsupported).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("BYTES_SCANNED_CAP_NOT_SUPPORTED");

        var zero = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"max_bytes_scanned_per_query":0}
                        """)
                .exchange();
        assertThat(zero).hasStatus(400);

        var grant = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"bytes_scanned_limit_override":5}
                        """.formatted(analyst.getId()))
                .exchange();
        assertThat(grant).hasStatus(422);
        assertThat(permissionRepository.existsByUser_IdAndDatasource_Id(analyst.getId(),
                ds.getId())).isFalse();
    }

    @Test
    void grantPermissionRoundTripsTheBytesScannedOverrideOnAWarehouse() {
        var ds = saveDatasource(primaryOrg, "WH");
        ds.setDbType(com.bablsoft.accessflow.core.api.DbType.SNOWFLAKE);
        datasourceRepository.save(ds);

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"bytes_scanned_limit_override":500000000000}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.bytes_scanned_limit_override").asNumber()
                .isEqualTo(500_000_000_000L);
    }

    @Test
    void updateDatasourcePasswordReencryptsIt() {
        var ds = saveDatasource(primaryOrg, "DS");
        var oldEncrypted = ds.getPasswordEncrypted();

        var result = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"password":"rotated-secret"}
                        """)
                .exchange();

        assertThat(result).hasStatus(200);
        var reloaded = datasourceRepository.findById(ds.getId()).orElseThrow();
        assertThat(reloaded.getPasswordEncrypted()).isNotEqualTo(oldEncrypted);
        assertThat(encryptionService.decrypt(reloaded.getPasswordEncrypted()))
                .isEqualTo("rotated-secret");
    }

    @Test
    void updateDatasourceRenameToConflictReturns409() {
        saveDatasource(primaryOrg, "Existing");
        var ds = saveDatasource(primaryOrg, "Other");

        var result = mvc.put().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Existing"}
                        """)
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_NAME_ALREADY_EXISTS");
    }

    @Test
    void deleteDatasourceSoftDeactivates() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.delete().uri("/api/v1/datasources/" + ds.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(204);
        var reloaded = datasourceRepository.findById(ds.getId()).orElseThrow();
        assertThat(reloaded.isActive()).isFalse();
    }

    @Test
    void grantPermissionCreates201() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"can_write":true,
                         "allowed_schemas":["public"]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.user_id").asString()
                .isEqualTo(analyst.getId().toString());
        assertThat(result).bodyJson().extractingPath("$.can_read").asBoolean().isTrue();
        assertThat(result).bodyJson().extractingPath("$.allowed_schemas").asArray()
                .containsExactly("public");
    }

    @Test
    void grantPermissionPersistsRestrictedColumns() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,
                         "restricted_columns":["public.users.ssn","public.users.email"]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.restricted_columns").asArray()
                .containsExactly("public.users.ssn", "public.users.email");
    }

    @Test
    void grantPermissionRejectsBlankRestrictedColumn() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,
                         "restricted_columns":["public.users.ssn", "  "]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void grantPermissionPersistsNormalizedDeniedColumns() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,
                         "denied_columns":["Public.Customer.National_ID","orders.card"]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.denied_columns").asArray()
                .containsExactly("public.customer.national_id", "orders.card");
    }

    @Test
    void grantPermissionRejectsUnqualifiedDeniedColumn() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"denied_columns":["national_id"]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void grantPermissionRoundTripsNormalizedDeniedSchemasAndTables() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"allowed_schemas":["crm"],
                         "denied_schemas":["HR","hr"],
                         "denied_tables":["CRM.Salary","bonus"]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.denied_schemas").asArray()
                .containsExactly("hr");
        assertThat(result).bodyJson().extractingPath("$.denied_tables").asArray()
                .containsExactly("crm.salary", "bonus");

        var listed = mvc.get().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(listed).hasStatus(200);
        assertThat(listed).bodyJson().extractingPath("$.content[0].denied_tables").asArray()
                .containsExactly("crm.salary", "bonus");
        assertThat(listed).bodyJson().extractingPath("$.content[0].denied_schemas").asArray()
                .containsExactly("hr");
    }

    @Test
    void grantPermissionRejectsBlankDeniedTable() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"denied_tables":["crm.salary","  "]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void grantPermissionRejectsDeniedEntriesThatCouldNeverMatch() {
        var ds = saveDatasource(primaryOrg, "DS");

        for (var body : List.of("\"denied_schemas\":[\"analytics.hr\"]",
                "\"denied_tables\":[\"sal*\"]", "\"denied_tables\":[\"crm..salary\"]")) {
            var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"user_id\":\"%s\",\"can_read\":true,%s}"
                            .formatted(analyst.getId(), body))
                    .exchange();

            assertThat(result).hasStatus(400);
        }
    }

    @Test
    void grantPermissionRejectsBlankDeniedSchema() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"denied_schemas":[""]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void grantPermissionRejectsTooManyDeniedSchemas() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"denied_schemas":%s}
                        """.formatted(analyst.getId(), jsonNames("s", 51)))
                .exchange();

        assertThat(result).hasStatus(400);
        assertThat(permissionRepository.existsByUser_IdAndDatasource_Id(analyst.getId(),
                ds.getId())).isFalse();
    }

    @Test
    void grantPermissionRejectsTooManyDeniedTables() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"denied_tables":%s}
                        """.formatted(analyst.getId(), jsonNames("t", 201)))
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void grantGroupPermissionRoundTripsDeniedSchemasAndTables() {
        var ds = saveDatasource(primaryOrg, "DS");
        var group = saveGroup(primaryOrg, "Analysts");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"group_id":"%s","can_read":true,
                         "denied_schemas":["Audit"],"denied_tables":["crm.salary"]}
                        """.formatted(group.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.denied_schemas").asArray()
                .containsExactly("audit");
        assertThat(result).bodyJson().extractingPath("$.denied_tables").asArray()
                .containsExactly("crm.salary");

        var listed = mvc.get().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(listed).hasStatus(200);
        assertThat(listed).bodyJson().extractingPath("$.content[0].denied_tables").asArray()
                .containsExactly("crm.salary");
    }

    @Test
    void grantGroupPermissionRejectsBlankDeniedTableAndOversizeDeniedSchemas() {
        var ds = saveDatasource(primaryOrg, "DS");
        var group = saveGroup(primaryOrg, "Analysts");

        var blank = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"group_id":"%s","can_read":true,"denied_tables":[" "]}
                        """.formatted(group.getId()))
                .exchange();
        assertThat(blank).hasStatus(400);

        var oversize = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"group_id":"%s","can_read":true,"denied_schemas":%s}
                        """.formatted(group.getId(), jsonNames("s", 51)))
                .exchange();
        assertThat(oversize).hasStatus(400);
    }

    @Test
    void grantPermissionRoundTripsDeniedShapesInDeclarationOrder() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true,"denied_shapes":["SUBQUERY","JOIN","JOIN"]}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.denied_shapes").asArray()
                .containsExactly("JOIN", "SUBQUERY");
        var listed = mvc.get().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();
        assertThat(listed).bodyJson().extractingPath("$.content[0].denied_shapes").asArray()
                .containsExactly("JOIN", "SUBQUERY");
    }

    @Test
    void grantPermissionRejectsUnknownNullOrTooManyDeniedShapes() {
        var ds = saveDatasource(primaryOrg, "DS");

        for (var shapes : List.of("[\"CROSS_APPLY\"]", "[null]",
                "[\"JOIN\",\"JOIN\",\"JOIN\",\"JOIN\",\"JOIN\",\"JOIN\",\"JOIN\",\"JOIN\",\"JOIN\"]")) {
            var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"user_id\":\"%s\",\"can_read\":true,\"denied_shapes\":%s}"
                            .formatted(analyst.getId(), shapes))
                    .exchange();

            assertThat(result).hasStatus(400);
        }
        assertThat(permissionRepository.existsByUser_IdAndDatasource_Id(analyst.getId(),
                ds.getId())).isFalse();
    }

    @Test
    void grantGroupPermissionRoundTripsDeniedShapes() {
        var ds = saveDatasource(primaryOrg, "DS");
        var group = saveGroup(primaryOrg, "Analysts");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"group_id":"%s","can_read":true,"denied_shapes":["WINDOW_FUNCTION","CTE"]}
                        """.formatted(group.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.denied_shapes").asArray()
                .containsExactly("CTE", "WINDOW_FUNCTION");
    }

    private static String jsonNames(String prefix, int count) {
        var names = new java.util.ArrayList<String>();
        for (int i = 0; i < count; i++) {
            names.add("\"" + prefix + i + "\"");
        }
        return "[" + String.join(",", names) + "]";
    }

    @Test
    void grantDuplicatePermissionReturns409() {
        var ds = saveDatasource(primaryOrg, "DS");
        savePermission(ds, analyst, admin, true, false, false);

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true}
                        """.formatted(analyst.getId()))
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_PERMISSION_ALREADY_EXISTS");
    }

    @Test
    void grantPermissionForUserInOtherOrgReturns422() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"user_id":"%s","can_read":true}
                        """.formatted(stranger.getId()))
                .exchange();

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("ILLEGAL_DATASOURCE_PERMISSION");
    }

    @Test
    void grantGroupPermissionCreates201() {
        var ds = saveDatasource(primaryOrg, "DS");
        var group = saveGroup(primaryOrg, "Analysts");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"group_id":"%s","can_read":true,"can_write":true,
                         "allowed_schemas":["public"]}
                        """.formatted(group.getId()))
                .exchange();

        assertThat(result).hasStatus(201);
        assertThat(result).bodyJson().extractingPath("$.group_id").asString()
                .isEqualTo(group.getId().toString());
        assertThat(result).bodyJson().extractingPath("$.group_name").asString().isEqualTo("Analysts");
        assertThat(result).bodyJson().extractingPath("$.can_write").asBoolean().isTrue();
    }

    @Test
    void grantDuplicateGroupPermissionReturns409() {
        var ds = saveDatasource(primaryOrg, "DS");
        var group = saveGroup(primaryOrg, "Analysts");
        saveGroupPermission(ds, group, admin);

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"group_id":"%s","can_read":true}
                        """.formatted(group.getId()))
                .exchange();

        assertThat(result).hasStatus(409);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_GROUP_PERMISSION_ALREADY_EXISTS");
    }

    @Test
    void grantGroupPermissionForUnknownGroupReturns404() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"group_id":"%s","can_read":true}
                        """.formatted(UUID.randomUUID()))
                .exchange();

        assertThat(result).hasStatus(404);
    }

    @Test
    void listGroupPermissionsReturnsAllForDatasource() {
        var ds = saveDatasource(primaryOrg, "DS");
        var group = saveGroup(primaryOrg, "Analysts");
        saveGroupPermission(ds, group, admin);

        var result = mvc.get().uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.content[*].group_name").asArray()
                .contains("Analysts");
    }

    @Test
    void revokeGroupPermissionReturns204() {
        var ds = saveDatasource(primaryOrg, "DS");
        var group = saveGroup(primaryOrg, "Analysts");
        var perm = saveGroupPermission(ds, group, admin);

        var result = mvc.delete()
                .uri("/api/v1/datasources/" + ds.getId() + "/permissions/groups/" + perm.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(204);
        assertThat(groupPermissionRepository.findById(perm.getId())).isEmpty();
    }

    @Test
    void listPermissionsReturnsAllForDatasource() {
        var ds = saveDatasource(primaryOrg, "DS");
        savePermission(ds, analyst, admin, true, false, false);

        var result = mvc.get().uri("/api/v1/datasources/" + ds.getId() + "/permissions")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.content[*].user_email").asArray()
                .contains("analyst@example.com");
    }

    @Test
    void revokePermissionReturns204() {
        var ds = saveDatasource(primaryOrg, "DS");
        var perm = savePermission(ds, analyst, admin, true, false, false);

        var result = mvc.delete()
                .uri("/api/v1/datasources/" + ds.getId() + "/permissions/" + perm.getId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(204);
        assertThat(permissionRepository.findById(perm.getId())).isEmpty();
    }

    @Test
    void revokeUnknownPermissionReturns404() {
        var ds = saveDatasource(primaryOrg, "DS");
        var randomId = UUID.randomUUID();

        var result = mvc.delete()
                .uri("/api/v1/datasources/" + ds.getId() + "/permissions/" + randomId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(404);
    }

    @Test
    void testConnectionFailsForUnreachableHost() {
        var ds = saveDatasource(primaryOrg, "DS");

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/test")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .exchange();

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error").asString()
                .isEqualTo("DATASOURCE_CONNECTION_TEST_FAILED");
    }

    @Test
    void testReplicaWithLiveValuesConnectsToContainer() {
        var ds = saveContainerDatasource(primaryOrg, "DS-Replica");
        var body = String.format(
                "{\"jdbc_url\":\"%s\",\"username\":\"%s\",\"password\":\"%s\"}",
                TestcontainersConfig.postgres.getJdbcUrl(),
                TestcontainersConfig.postgres.getUsername(),
                TestcontainersConfig.postgres.getPassword());

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/test-replica")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.ok").asBoolean().isTrue();
    }

    @Test
    void testReplicaWithMissingFieldsFailsValidation() {
        var ds = saveContainerDatasource(primaryOrg, "DS-Replica-Validation");
        var body = "{\"jdbc_url\":\"\",\"username\":\"\"}";

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/test-replica")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();

        assertThat(result).hasStatus(400);
    }

    @Test
    void testReplicaFallsBackToPersistedPasswordViaReplicaId() {
        var ds = saveContainerDatasourceWithReplica(primaryOrg, "DS-Replica-Pw");
        var replicaId = ds.getReadReplicas().get(0).getId();
        var body = String.format(
                "{\"jdbc_url\":\"%s\",\"username\":\"%s\",\"replica_id\":\"%s\"}",
                TestcontainersConfig.postgres.getJdbcUrl(),
                TestcontainersConfig.postgres.getUsername(),
                replicaId);

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/test-replica")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();

        assertThat(result).hasStatus(200);
    }

    @Test
    void testReplicaConnectsWithTheStoredUrlWhenTheMaskedFormIsSent() {
        var ds = saveContainerDatasourceWithReplica(primaryOrg, "DS-Replica-Url");
        var pg = TestcontainersConfig.postgres;
        var replica = ds.getReadReplicas().get(0);
        var separator = pg.getJdbcUrl().contains("?") ? "&" : "?";
        replica.setJdbcUrl(pg.getJdbcUrl() + separator + "password=" + pg.getPassword());
        datasourceRepository.save(ds);
        var body = String.format(
                "{\"jdbc_url\":\"%s\",\"username\":\"%s\",\"replica_id\":\"%s\"}",
                pg.getJdbcUrl() + separator + "password=<redacted>", pg.getUsername(),
                replica.getId());

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/test-replica")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();

        assertThat(result).hasStatus(200);
        assertThat(result).bodyJson().extractingPath("$.ok").asBoolean().isTrue();
    }

    @Test
    void testReplicaRefusesTheStoredPasswordForAChangedUrl() {
        var ds = saveContainerDatasourceWithReplica(primaryOrg, "DS-Replica-Changed-Url");
        var pg = TestcontainersConfig.postgres;
        var separator = pg.getJdbcUrl().contains("?") ? "&" : "?";
        var body = String.format(
                "{\"jdbc_url\":\"%s\",\"username\":\"%s\",\"replica_id\":\"%s\"}",
                pg.getJdbcUrl() + separator + "ApplicationName=changed", pg.getUsername(),
                ds.getReadReplicas().get(0).getId());

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/test-replica")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();

        assertThat(result).hasStatus(422);
        assertThat(result).bodyJson().extractingPath("$.error")
                .isEqualTo("DATASOURCE_REPLICA_PASSWORD_REQUIRED");
    }

    @Test
    void testReplicaWithoutPasswordAndWithoutReplicaIdReturns422() {
        var ds = saveContainerDatasourceWithReplica(primaryOrg, "DS-Replica-NoId");
        var body = String.format(
                "{\"jdbc_url\":\"%s\",\"username\":\"%s\"}",
                TestcontainersConfig.postgres.getJdbcUrl(),
                TestcontainersConfig.postgres.getUsername());

        var result = mvc.post().uri("/api/v1/datasources/" + ds.getId() + "/test-replica")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();

        assertThat(result).hasStatus(422);
    }

    @Test
    void getSchemaReturnsForeignKeysForReferencingTables() throws Exception {
        try (var conn = java.sql.DriverManager.getConnection(
                TestcontainersConfig.postgres.getJdbcUrl(),
                TestcontainersConfig.postgres.getUsername(),
                TestcontainersConfig.postgres.getPassword());
             var stmt = conn.createStatement()) {
            stmt.execute("DROP SCHEMA IF EXISTS er_diagram_test CASCADE");
            stmt.execute("CREATE SCHEMA er_diagram_test");
            stmt.execute("""
                    CREATE TABLE er_diagram_test.parent (
                        id uuid PRIMARY KEY,
                        name varchar(100)
                    )""");
            stmt.execute("""
                    CREATE TABLE er_diagram_test.child (
                        id uuid PRIMARY KEY,
                        parent_id uuid NOT NULL REFERENCES er_diagram_test.parent(id),
                        notes text
                    )""");
        }

        try {
            var ds = saveContainerDatasource(primaryOrg, "ER-Test-DS");

            var result = mvc.get().uri("/api/v1/datasources/" + ds.getId() + "/schema")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                    .exchange();

            assertThat(result).hasStatus(200);
            var json = result.getResponse().getContentAsString();

            var mapper = new tools.jackson.databind.ObjectMapper();
            var root = mapper.readTree(json);
            var erSchema = java.util.stream.StreamSupport.stream(root.get("schemas").spliterator(), false)
                    .filter(s -> "er_diagram_test".equals(s.get("name").asString()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("er_diagram_test schema missing"));

            var childTable = java.util.stream.StreamSupport.stream(erSchema.get("tables").spliterator(), false)
                    .filter(t -> "child".equals(t.get("name").asString()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("child table missing"));
            assertThat(childTable.get("foreign_keys")).isNotNull();
            assertThat(childTable.get("foreign_keys")).hasSize(1);
            var fk = childTable.get("foreign_keys").get(0);
            assertThat(fk.get("from_column").asString()).isEqualTo("parent_id");
            assertThat(fk.get("to_table").asString()).isEqualTo("parent");
            assertThat(fk.get("to_column").asString()).isEqualTo("id");

            var parentTable = java.util.stream.StreamSupport.stream(erSchema.get("tables").spliterator(), false)
                    .filter(t -> "parent".equals(t.get("name").asString()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("parent table missing"));
            assertThat(parentTable.get("foreign_keys")).isNotNull();
            assertThat(parentTable.get("foreign_keys")).isEmpty();
        } finally {
            try (var conn = java.sql.DriverManager.getConnection(
                    TestcontainersConfig.postgres.getJdbcUrl(),
                    TestcontainersConfig.postgres.getUsername(),
                    TestcontainersConfig.postgres.getPassword());
                 var stmt = conn.createStatement()) {
                stmt.execute("DROP SCHEMA IF EXISTS er_diagram_test CASCADE");
            }
        }
    }

    private DatasourceEntity saveContainerDatasource(OrganizationEntity org, String name) {
        var pg = TestcontainersConfig.postgres;
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName(name);
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost(pg.getHost());
        ds.setPort(pg.getMappedPort(5432));
        ds.setDatabaseName(pg.getDatabaseName());
        ds.setUsername(pg.getUsername());
        ds.setPasswordEncrypted(encryptionService.encrypt(pg.getPassword()));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(2);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private DatasourceEntity saveContainerDatasourceWithReplica(OrganizationEntity org, String name) {
        var ds = saveContainerDatasource(org, name);
        var pg = TestcontainersConfig.postgres;
        var replica = new com.bablsoft.accessflow.core.internal.persistence.entity
                .DatasourceReadReplicaEntity();
        replica.setId(UUID.randomUUID());
        replica.setDatasource(ds);
        replica.setJdbcUrl(pg.getJdbcUrl());
        replica.setUsername(pg.getUsername());
        replica.setPasswordEncrypted(encryptionService.encrypt(pg.getPassword()));
        replica.setPosition(0);
        ds.getReadReplicas().add(replica);
        return datasourceRepository.save(ds);
    }

    private OrganizationEntity saveOrg(String name, String slug) {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName(name);
        org.setSlug(slug);
        return organizationRepository.save(org);
    }

    private UserEntity saveUser(OrganizationEntity org, String email, String displayName,
                                UserRoleType role) {
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(email);
        user.setDisplayName(displayName);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    // A row written before #1520 — credentials in both connection URLs.
    private DatasourceEntity saveLegacyCredentialUrlDatasource(OrganizationEntity org, String name) {
        var ds = saveDatasource(org, name);
        ds.setDbType(DbType.NEO4J);
        ds.setJdbcUrlOverride("neo4j+s://svc:url-secret@graph.example.com");
        var replica = new com.bablsoft.accessflow.core.internal.persistence.entity
                .DatasourceReadReplicaEntity();
        replica.setId(UUID.randomUUID());
        replica.setDatasource(ds);
        replica.setJdbcUrl("jdbc:postgresql://replica:5432/app?password=url-secret");
        replica.setPosition(0);
        ds.getReadReplicas().add(replica);
        return datasourceRepository.save(ds);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity org, String name) {
        var ds = new DatasourceEntity();
        ds.setId(UUID.randomUUID());
        ds.setOrganization(org);
        ds.setName(name);
        ds.setDbType(DbType.POSTGRESQL);
        ds.setHost("nope.invalid");
        ds.setPort(65000);
        ds.setDatabaseName("appdb");
        ds.setUsername("svc");
        ds.setPasswordEncrypted(encryptionService.encrypt("seed-password"));
        ds.setSslMode(SslMode.DISABLE);
        ds.setConnectionPoolSize(10);
        ds.setMaxRowsPerQuery(1000);
        ds.setRequireReviewReads(false);
        ds.setRequireReviewWrites(true);
        ds.setAiAnalysisEnabled(false);
        ds.setActive(true);
        return datasourceRepository.save(ds);
    }

    private DatasourceUserPermissionEntity savePermission(DatasourceEntity ds, UserEntity user,
                                                          UserEntity grantedBy, boolean canRead,
                                                          boolean canWrite, boolean canDdl) {
        var perm = new DatasourceUserPermissionEntity();
        perm.setId(UUID.randomUUID());
        perm.setDatasource(ds);
        perm.setUser(user);
        perm.setCreatedBy(grantedBy);
        perm.setCanRead(canRead);
        perm.setCanWrite(canWrite);
        perm.setCanDdl(canDdl);
        return permissionRepository.save(perm);
    }

    private com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity saveGroup(
            OrganizationEntity org, String name) {
        var group = new com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganization(org);
        group.setName(name);
        return userGroupRepository.save(group);
    }

    private com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity
            saveGroupPermission(DatasourceEntity ds,
                                com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity group,
                                UserEntity grantedBy) {
        var perm =
                new com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity();
        perm.setId(UUID.randomUUID());
        perm.setOrganizationId(ds.getOrganization().getId());
        perm.setDatasource(ds);
        perm.setGroup(group);
        perm.setCreatedBy(grantedBy);
        perm.setCanRead(true);
        return groupPermissionRepository.save(perm);
    }

    private void addToGroup(UserEntity user,
                           com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity group) {
        var membership =
                new com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity();
        membership.setId(new com.bablsoft.accessflow.core.internal.persistence.entity
                .UserGroupMembershipEntity.Id(user.getId(), group.getId()));
        membership.setUser(user);
        membership.setGroup(group);
        membershipRepository.save(membership);
    }

    private String generateToken(UserEntity entity) {
        var view = new com.bablsoft.accessflow.core.api.UserView(
                entity.getId(),
                entity.getEmail(),
                entity.getDisplayName(),
                entity.getRole(),
                entity.getOrganization().getId(),
                entity.isActive(),
                entity.getAuthProvider(),
                entity.getPasswordHash(),
                entity.getLastLoginAt(),
                entity.getPreferredLanguage(),
                entity.isTotpEnabled(),
                entity.getCreatedAt());
        return jwtService.generateAccessToken(view);
    }
}
