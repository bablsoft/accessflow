package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.events.UserDefaultGroupsAssignedEvent;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserGroupMembershipSource;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupMembershipRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserGroupRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Adds a person who has just been created to the organization's default groups (#1490). Called once
 * per person, inside the transaction that creates them, and never for a service account.
 */
@Component
@RequiredArgsConstructor
class NewUserGroupAssigner {

    private final UserGroupRepository userGroupRepository;
    private final UserGroupMembershipRepository membershipRepository;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * @param user the managed entity {@code save} returned
     * @return the groups the user joined; empty when the organization has no default group
     */
    Set<UUID> assign(UserEntity user) {
        var organizationId = user.getOrganization().getId();
        var joined = new LinkedHashSet<UUID>();
        for (var group : userGroupRepository.findByOrganization_IdAndDefaultForNewUsersTrue(organizationId)) {
            // SCIM may have claimed the group after it was marked; its members are the IdP's then.
            if (group.getScimExternalId() != null) {
                continue;
            }
            var membership = new UserGroupMembershipEntity();
            membership.setId(new UserGroupMembershipEntity.Id(user.getId(), group.getId()));
            membership.setUser(user);
            membership.setGroup(group);
            // MANUAL is what keeps IdP and SCIM sync from removing the row.
            membership.setSource(UserGroupMembershipSource.MANUAL);
            membership.setJoinedAt(Instant.now());
            membershipRepository.save(membership);
            joined.add(group.getId());
        }
        if (!joined.isEmpty()) {
            eventPublisher.publishEvent(
                    new UserDefaultGroupsAssignedEvent(user.getId(), organizationId, joined));
        }
        return joined;
    }
}
