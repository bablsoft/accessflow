package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.DatasourcePermissionContribution;
import com.bablsoft.accessflow.core.api.DatasourcePermissionSourceKind;
import com.bablsoft.accessflow.core.api.DatasourceUserPermissionLookupService;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceGroupPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceUserPermissionEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceGroupPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceUserPermissionRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** One user's contributions across datasources against a real Postgres (#1448). */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class UserContributionLookupIntegrationTest {

    private static final Instant FAR_FUTURE = Instant.parse("2099-01-01T00:00:00Z");

    @Autowired DatasourceUserPermissionLookupService service;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired DatasourceRepository datasourceRepository;
    @Autowired DatasourceUserPermissionRepository permissionRepository;
    @Autowired DatasourceGroupPermissionRepository groupPermissionRepository;
    @Autowired UserGroupRepository userGroupRepository;
    @Autowired UserGroupMembershipRepository membershipRepository;

    private final List<UUID> createdPermissionIds = new ArrayList<>();
    private final List<UUID> createdGroupPermissionIds = new ArrayList<>();
    private final List<UUID> createdGroupIds = new ArrayList<>();
    private final List<UUID> createdDatasourceIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdOrganizationIds = new ArrayList<>();

    private OrganizationEntity org;
    private DatasourceEntity dsA;
    private DatasourceEntity dsB;
    private DatasourceEntity dsC;
    private UserEntity reader;
    private UserEntity colleague;
    private UserGroupEntity analysts;
    private UserGroupEntity oncall;
    private UserGroupEntity foreign;

    @BeforeEach
    void setUp() {
        org = saveOrg("mine");
        dsA = saveDatasource(org);
        dsB = saveDatasource(org);
        dsC = saveDatasource(org);
        reader = saveUser(org);
        colleague = saveUser(org);
        analysts = saveGroup(org, "analysts-" + UUID.randomUUID());
        oncall = saveGroup(org, "oncall-" + UUID.randomUUID());
        foreign = saveGroup(org, "foreign-" + UUID.randomUUID());
        saveMembership(analysts, reader);
        saveMembership(oncall, reader);
        saveMembership(foreign, colleague);
    }

    // Scoped to this class's rows: the Testcontainers database is shared across classes.
    @AfterEach
    void cleanup() {
        membershipRepository.deleteAll(createdGroupIds.stream()
                .flatMap(id -> membershipRepository.findAllByGroup_Id(id).stream()).toList());
        groupPermissionRepository.deleteAllById(createdGroupPermissionIds);
        permissionRepository.deleteAllById(createdPermissionIds);
        userGroupRepository.deleteAllById(createdGroupIds);
        datasourceRepository.deleteAllById(createdDatasourceIds);
        userRepository.deleteAllById(createdUserIds);
        organizationRepository.deleteAllById(createdOrganizationIds);
    }

    @Test
    void returnsOnlyTheUsersOwnUnexpiredGrantsAcrossDatasources() {
        saveDirect(dsA, reader, FAR_FUTURE);
        saveDirect(dsC, reader, Instant.now().minusSeconds(60));
        saveDirect(dsC, colleague, null);
        saveGroupPermission(dsA, analysts, null);
        saveGroupPermission(dsB, oncall, FAR_FUTURE);
        saveGroupPermission(dsC, oncall, Instant.now().minusSeconds(60));
        saveGroupPermission(dsC, foreign, null);

        var contributions = service.findContributionsForUser(reader.getId());

        assertThat(contributions).extracting(DatasourcePermissionContribution::userId)
                .containsOnly(reader.getId());
        assertThat(contributions).extracting(DatasourcePermissionContribution::sourceKind,
                        DatasourcePermissionContribution::datasourceId,
                        DatasourcePermissionContribution::groupName,
                        DatasourcePermissionContribution::expiresAt)
                .containsExactlyInAnyOrder(
                        tuple(DatasourcePermissionSourceKind.DIRECT, dsA.getId(), null, FAR_FUTURE),
                        tuple(DatasourcePermissionSourceKind.GROUP, dsA.getId(), analysts.getName(),
                                null),
                        tuple(DatasourcePermissionSourceKind.GROUP, dsB.getId(), oncall.getName(),
                                FAR_FUTURE));
    }

    @Test
    void agreesWithThePerDatasourceLookup() {
        saveDirect(dsA, reader, FAR_FUTURE);
        saveGroupPermission(dsA, analysts, null);
        saveGroupPermission(dsB, oncall, null);

        assertThat(service.findContributionsForUser(reader.getId()))
                .filteredOn(c -> c.datasourceId().equals(dsA.getId()))
                .containsExactlyInAnyOrderElementsOf(
                        service.findContributions(reader.getId(), dsA.getId()));
    }

    // Loaded with the row, so naming the groups costs no query per group.
    @Test
    void theGroupIsFetchedWithItsPermissionRow() {
        saveGroupPermission(dsA, analysts, null);
        saveGroupPermission(dsB, oncall, null);

        var rows = groupPermissionRepository.findAllWithGroupByGroupIdIn(
                List.of(analysts.getId(), oncall.getId()));

        assertThat(rows).hasSize(2).allMatch(p -> Hibernate.isInitialized(p.getGroup()));
    }

    private void saveDirect(DatasourceEntity ds, UserEntity user, Instant expiresAt) {
        var p = new DatasourceUserPermissionEntity();
        p.setId(UUID.randomUUID());
        p.setDatasource(ds);
        p.setUser(user);
        p.setCanRead(true);
        p.setExpiresAt(expiresAt);
        p.setCreatedBy(user);
        createdPermissionIds.add(p.getId());
        permissionRepository.save(p);
    }

    private void saveGroupPermission(DatasourceEntity ds, UserGroupEntity group,
                                     Instant expiresAt) {
        var p = new DatasourceGroupPermissionEntity();
        p.setId(UUID.randomUUID());
        p.setOrganizationId(org.getId());
        p.setDatasource(ds);
        p.setGroup(group);
        p.setCanRead(true);
        p.setExpiresAt(expiresAt);
        p.setCreatedBy(reader);
        createdGroupPermissionIds.add(p.getId());
        groupPermissionRepository.save(p);
    }

    private void saveMembership(UserGroupEntity group, UserEntity user) {
        var m = new UserGroupMembershipEntity();
        m.setUser(user);
        m.setGroup(group);
        membershipRepository.save(m);
    }

    private UserGroupEntity saveGroup(OrganizationEntity org, String name) {
        var g = new UserGroupEntity();
        g.setId(UUID.randomUUID());
        g.setOrganization(org);
        g.setName(name);
        createdGroupIds.add(g.getId());
        return userGroupRepository.save(g);
    }

    private OrganizationEntity saveOrg(String name) {
        var o = new OrganizationEntity();
        o.setId(UUID.randomUUID());
        o.setName(name);
        o.setSlug(name + "-" + UUID.randomUUID());
        createdOrganizationIds.add(o.getId());
        return organizationRepository.save(o);
    }

    private UserEntity saveUser(OrganizationEntity org) {
        var u = new UserEntity();
        u.setId(UUID.randomUUID());
        u.setEmail("u-" + UUID.randomUUID() + "@example.com");
        u.setDisplayName("User");
        u.setPasswordHash("hashed");
        u.setRole(UserRoleType.ANALYST);
        u.setAuthProvider(AuthProviderType.LOCAL);
        u.setActive(true);
        u.setOrganization(org);
        createdUserIds.add(u.getId());
        return userRepository.save(u);
    }

    private DatasourceEntity saveDatasource(OrganizationEntity org) {
        var d = new DatasourceEntity();
        d.setId(UUID.randomUUID());
        d.setOrganization(org);
        d.setName("uc-ds-" + UUID.randomUUID());
        d.setDbType(DbType.POSTGRESQL);
        d.setHost("h");
        d.setPort(5432);
        d.setDatabaseName("db");
        d.setUsername("u");
        d.setPasswordEncrypted("ENC");
        d.setAiAnalysisEnabled(false);
        d.setActive(true);
        d.setCreatedAt(Instant.now());
        createdDatasourceIds.add(d.getId());
        return datasourceRepository.save(d);
    }
}
