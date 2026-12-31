package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.events.UserDefaultGroupsAssignedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipSource;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NewUserGroupAssignerTest {

    @Mock UserGroupRepository userGroupRepository;
    @Mock UserGroupMembershipRepository membershipRepository;
    @Mock ApplicationEventPublisher eventPublisher;

    private NewUserGroupAssigner assigner;
    private OrganizationEntity organization;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        assigner = new NewUserGroupAssigner(userGroupRepository, membershipRepository, eventPublisher);
        organization = new OrganizationEntity();
        organization.setId(UUID.randomUUID());
        user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setOrganization(organization);
    }

    @Test
    void joinsNothingAndPublishesNothingWithoutDefaultGroups() {
        defaultGroups();

        assertThat(assigner.assign(user)).isEmpty();
        verifyNoInteractions(membershipRepository, eventPublisher);
    }

    @Test
    void joinsEveryDefaultGroupManuallyAndPublishesOneEvent() {
        var first = group(null);
        var second = group(null);
        defaultGroups(first, second);

        assertThat(assigner.assign(user)).containsExactly(first.getId(), second.getId());

        var saved = ArgumentCaptor.forClass(UserGroupMembershipEntity.class);
        verify(membershipRepository, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(membership -> {
            assertThat(membership.getUser()).isSameAs(user);
            assertThat(membership.getSource()).isEqualTo(UserGroupMembershipSource.MANUAL);
            assertThat(membership.getJoinedAt()).isNotNull();
        });
        assertThat(saved.getAllValues()).extracting(UserGroupMembershipEntity::getId).containsExactly(
                new UserGroupMembershipEntity.Id(user.getId(), first.getId()),
                new UserGroupMembershipEntity.Id(user.getId(), second.getId()));
        verify(eventPublisher).publishEvent(new UserDefaultGroupsAssignedEvent(
                user.getId(), organization.getId(), Set.of(first.getId(), second.getId())));
    }

    @Test
    void skipsAGroupScimClaimedAfterItWasMarked() {
        var claimed = group("ext-1");
        var open = group(null);
        defaultGroups(claimed, open);

        assertThat(assigner.assign(user)).containsExactly(open.getId());
        verify(membershipRepository, times(1)).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void publishesNothingWhenEveryDefaultGroupIsScimManaged() {
        defaultGroups(group("ext-1"));

        assertThat(assigner.assign(user)).isEmpty();
        verifyNoInteractions(membershipRepository, eventPublisher);
    }

    private void defaultGroups(UserGroupEntity... groups) {
        when(userGroupRepository.findByOrganization_IdAndDefaultForNewUsersTrue(organization.getId()))
                .thenReturn(List.of(groups));
    }

    private UserGroupEntity group(String scimExternalId) {
        var group = new UserGroupEntity();
        group.setId(UUID.randomUUID());
        group.setOrganization(organization);
        group.setDefaultForNewUsers(true);
        group.setScimExternalId(scimExternalId);
        return group;
    }
}
