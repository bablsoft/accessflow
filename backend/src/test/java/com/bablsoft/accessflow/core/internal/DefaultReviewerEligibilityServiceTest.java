package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.DatasourceReviewerEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.DatasourceReviewerRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultReviewerEligibilityServiceTest {

    @Mock DatasourceReviewerRepository reviewerRepository;
    @Mock UserGroupMembershipRepository membershipRepository;

    private DefaultReviewerEligibilityService service;

    @BeforeEach
    void setUp() {
        service = new DefaultReviewerEligibilityService(reviewerRepository, membershipRepository);
    }

    @Test
    void emptyResultReturnsEmptyOptional() {
        var datasourceId = UUID.randomUUID();
        when(reviewerRepository.findAllByDatasource_Id(datasourceId)).thenReturn(List.of());

        var result = service.findEligibleReviewerIds(datasourceId);

        assertThat(result).isEmpty();
    }

    @Test
    void directUserReviewersAreReturned() {
        var datasourceId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var entity = new DatasourceReviewerEntity();
        var user = new UserEntity();
        user.setId(userId);
        entity.setUser(user);
        when(reviewerRepository.findAllByDatasource_Id(datasourceId)).thenReturn(List.of(entity));

        var result = service.findEligibleReviewerIds(datasourceId);

        assertThat(result).hasValueSatisfying(set -> assertThat(set).containsExactly(userId));
    }

    @Test
    void groupReviewerExpandsToMembers() {
        var datasourceId = UUID.randomUUID();
        var groupId = UUID.randomUUID();
        var entity = new DatasourceReviewerEntity();
        var group = new UserGroupEntity();
        group.setId(groupId);
        entity.setGroup(group);
        var member1 = UUID.randomUUID();
        var member2 = UUID.randomUUID();
        when(reviewerRepository.findAllByDatasource_Id(datasourceId)).thenReturn(List.of(entity));
        when(membershipRepository.findUserIdsInGroups(anyList()))
                .thenReturn(List.of(member1, member2));

        var result = service.findEligibleReviewerIds(datasourceId);

        assertThat(result).hasValueSatisfying(set ->
                assertThat(set).containsExactlyInAnyOrder(member1, member2));
    }

    @Test
    void hasDatasourceScopedReviewersDelegatesToRepository() {
        var datasourceId = UUID.randomUUID();
        when(reviewerRepository.existsByDatasource_Id(datasourceId)).thenReturn(true);

        assertThat(service.hasDatasourceScopedReviewers(datasourceId)).isTrue();
    }

    @Test
    void batchResolvesUsersAndGroupsPerDatasource() {
        var direct = UUID.randomUUID();
        var grouped = UUID.randomUUID();
        var emptyGroup = UUID.randomUUID();
        var unassigned = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var groupId = UUID.randomUUID();
        var emptyGroupId = UUID.randomUUID();
        var member = UUID.randomUUID();
        var ids = List.of(direct, grouped, emptyGroup, unassigned);
        when(reviewerRepository.findAllByDatasource_IdIn(ids)).thenReturn(List.of(
                assignment(direct, userId, null),
                assignment(grouped, userId, null),
                assignment(grouped, null, groupId),
                assignment(emptyGroup, null, emptyGroupId)));
        when(membershipRepository.findAllByGroup_IdIn(Set.of(groupId, emptyGroupId)))
                .thenReturn(List.of(membership(groupId, member)));

        assertThat(service.findEligibleReviewerIdsByDatasource(ids)).isEqualTo(Map.of(
                direct, Set.of(userId),
                grouped, Set.of(userId, member),
                emptyGroup, Set.of()));
    }

    @Test
    void batchWithoutGroupsReadsNoMemberships() {
        var datasourceId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        when(reviewerRepository.findAllByDatasource_IdIn(List.of(datasourceId)))
                .thenReturn(List.of(assignment(datasourceId, userId, null)));

        assertThat(service.findEligibleReviewerIdsByDatasource(List.of(datasourceId)))
                .isEqualTo(Map.of(datasourceId, Set.of(userId)));
        verifyNoInteractions(membershipRepository);
    }

    @Test
    void batchOfNothingRunsNoQuery() {
        assertThat(service.findEligibleReviewerIdsByDatasource(List.of())).isEmpty();
        verifyNoInteractions(reviewerRepository, membershipRepository);
    }

    private static DatasourceReviewerEntity assignment(UUID datasourceId, UUID userId, UUID groupId) {
        var datasource = new DatasourceEntity();
        datasource.setId(datasourceId);
        var assignment = new DatasourceReviewerEntity();
        assignment.setDatasource(datasource);
        if (userId != null) {
            assignment.setUser(user(userId));
        }
        if (groupId != null) {
            assignment.setGroup(group(groupId));
        }
        return assignment;
    }

    private static UserGroupMembershipEntity membership(UUID groupId, UUID userId) {
        var membership = new UserGroupMembershipEntity();
        membership.setGroup(group(groupId));
        membership.setUser(user(userId));
        return membership;
    }

    private static UserEntity user(UUID id) {
        var user = new UserEntity();
        user.setId(id);
        return user;
    }

    private static UserGroupEntity group(UUID id) {
        var group = new UserGroupEntity();
        group.setId(id);
        return group;
    }
}
