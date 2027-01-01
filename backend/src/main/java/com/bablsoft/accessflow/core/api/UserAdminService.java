package com.bablsoft.accessflow.core.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface UserAdminService {

    /**
     * Lists the organization's users, optionally only one {@link PrincipalType} (#875) and only
     * those whose email or display name contains {@code q}, under the {@link TextSearch} rule.
     */
    PageResponse<UserView> listUsers(UUID organizationId, PrincipalType principalType, String q,
                                     PageRequest pageRequest);

    /**
     * Every active user of the organization, for callers that only need to pick one: ordered by display
     * name, or by email without one, ignoring case.
     */
    List<UserOptionView> listActiveOptions(UUID organizationId);

    /**
     * Creates a user and nothing else. The service-account, bootstrap and setup-wizard paths write
     * through it; a path that creates a person calls {@link #createHumanUser}.
     */
    UserView createUser(CreateUserCommand command);

    /**
     * {@link #createUser} for a person (#1490): the new user also joins every group of the
     * organization marked as default for new users, in the same transaction.
     */
    UserView createHumanUser(CreateUserCommand command);

    UserView updateUser(UUID id, UUID organizationId, UUID currentUserId, UpdateUserCommand command);

    /**
     * {@link #updateUser} for the admin-users surface (#1130): refuses a {@code SERVICE_ACCOUNT}
     * target with {@link UserIsServiceAccountException}, after the organization check.
     */
    UserView updateHumanUser(UUID id, UUID organizationId, UUID currentUserId, UpdateUserCommand command);

    /**
     * Returns the admin-set attribute map for a user, resolvable in row-security predicates as
     * {@code :user.<key>}. Empty when none are set. Throws {@link UserNotFoundException} when the
     * user is not in {@code organizationId}.
     */
    Map<String, String> getUserAttributes(UUID id, UUID organizationId);

    UserView deactivateUser(UUID id, UUID organizationId, UUID currentUserId);

    /**
     * {@link #deactivateUser} for the admin-users surface (#1130): refuses a {@code SERVICE_ACCOUNT}
     * target with {@link UserIsServiceAccountException}, after the self and organization checks.
     */
    UserView deactivateHumanUser(UUID id, UUID organizationId, UUID currentUserId);

    /**
     * Sets the orthogonal platform-admin capability on a user (AF-456). Used by bootstrap to
     * promote a pre-existing admin to a platform admin on a re-run. Throws
     * {@link UserNotFoundException} when the user does not exist.
     */
    UserView setPlatformAdmin(UUID id, boolean platformAdmin);

    /**
     * Sets the person-vs-service-account discriminator (#868). The {@code serviceaccounts} module
     * is the only intended caller: it pairs this with the {@code service_accounts} detail row in one
     * transaction so the two can never drift; {@code PrincipalTypeChokepointTest} (ArchUnit) fails
     * the build on any other caller. Throws
     * {@link UserNotFoundException} when the user is not in {@code organizationId}.
     */
    UserView setPrincipalType(UUID id, UUID organizationId, PrincipalType principalType);

    Map<UUID, UserView> findByIds(UUID organizationId, Collection<UUID> ids);
}
