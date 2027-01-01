package com.bablsoft.accessflow.security.internal;

import com.bablsoft.accessflow.core.api.RoleNotFoundException;
import com.bablsoft.accessflow.core.api.RoleLookupService;
import com.bablsoft.accessflow.core.api.CreateUserCommand;
import com.bablsoft.accessflow.core.api.OrganizationLookupService;
import com.bablsoft.accessflow.core.api.PageRequest;
import com.bablsoft.accessflow.core.api.PageResponse;
import com.bablsoft.accessflow.core.api.QuotaService;
import com.bablsoft.accessflow.core.api.SortOrder;
import com.bablsoft.accessflow.core.api.SystemSmtpNotConfiguredException;
import com.bablsoft.accessflow.core.api.SystemSmtpService;
import com.bablsoft.accessflow.core.api.UserAdminService;
import com.bablsoft.accessflow.core.api.UserGroupMembershipSourceType;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserQueryService;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.security.api.AcceptedInvitation;
import com.bablsoft.accessflow.security.api.DuplicatePendingInvitationException;
import com.bablsoft.accessflow.security.api.InvitationAlreadyAcceptedException;
import com.bablsoft.accessflow.security.api.InvitationEmailAlreadyMemberException;
import com.bablsoft.accessflow.security.api.InvitationExpiredException;
import com.bablsoft.accessflow.security.api.InvitationGroupsForbiddenException;
import com.bablsoft.accessflow.security.api.InvitationNotFoundException;
import com.bablsoft.accessflow.security.api.InvitationPreview;
import com.bablsoft.accessflow.security.api.InvitationRevokedException;
import com.bablsoft.accessflow.security.api.InviteUserCommand;
import com.bablsoft.accessflow.security.api.IssuedInvitation;
import com.bablsoft.accessflow.security.api.SystemSmtpNotConfiguredForInviteException;
import com.bablsoft.accessflow.security.api.UserInvitationFilter;
import com.bablsoft.accessflow.security.api.UserInvitationGroupView;
import com.bablsoft.accessflow.security.api.UserInvitationService;
import com.bablsoft.accessflow.security.api.UserInvitationStatusType;
import com.bablsoft.accessflow.security.api.UserInvitationView;
import com.bablsoft.accessflow.security.internal.config.InvitationProperties;
import com.bablsoft.accessflow.security.internal.persistence.entity.UserInvitationEntity;
import com.bablsoft.accessflow.security.internal.persistence.repo.UserInvitationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
@Slf4j
class DefaultUserInvitationService implements UserInvitationService {

    private static final int TOKEN_BYTES = 32;
    private static final int MAX_GROUPS = 20;
    private static final String PENDING_EMAIL_INDEX = "uq_user_invitations_pending_email";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** The entity also holds the hash of the invitation token. */
    private static final Set<String> SORTABLE_PROPERTIES =
            Set.of("email", "displayName", "status", "expiresAt", "createdAt", "id");

    private final UserInvitationRepository repository;
    private final SystemSmtpService systemSmtpService;
    private final UserAdminService userAdminService;
    private final QuotaService quotaService;
    private final RoleLookupService roleLookupService;
    private final OrganizationLookupService organizationLookupService;
    private final PasswordEncoder passwordEncoder;
    private final SpringTemplateEngine templateEngine;
    private final InvitationProperties properties;
    private final UserQueryService userQueryService;
    private final UserGroupService userGroupService;
    private final Clock clock;

    @Override
    @Transactional
    public IssuedInvitation invite(InviteUserCommand command, UUID organizationId, UUID invitedByUserId) {
        if (command == null || command.email() == null || command.email().isBlank()) {
            throw new IllegalArgumentException("Invitation email is required");
        }
        var normalizedEmail = command.email().trim();
        ensureSystemSmtpReady(organizationId);
        // Read first: it waits for an acceptance in progress, whose new user the next check then sees.
        var pending = repository.findByEmailForUpdate(organizationId, normalizedEmail,
                UserInvitationStatusType.PENDING).orElse(null);
        if (userQueryService.existsByEmailInOrganization(organizationId, normalizedEmail)) {
            throw new InvitationEmailAlreadyMemberException();
        }
        var groupIds = requireGroups(command, organizationId);
        if (pending != null && !isExpired(pending)) {
            throw new DuplicatePendingInvitationException(pending.getId());
        }
        var entity = pending;
        if (entity == null) {
            // Soft pre-check so the admin gets early feedback; the authoritative seat check runs at
            // acceptance time in UserAdminService.createUser (a pending invite does not reserve a seat).
            quotaService.checkUserQuota(organizationId);
            entity = new UserInvitationEntity();
            entity.setId(UUID.randomUUID());
            entity.setOrganizationId(organizationId);
            entity.setCreatedAt(clock.instant());
        }
        entity.setEmail(normalizedEmail);
        applyRole(entity, command, organizationId);
        entity.setGroupIds(groupIds);
        entity.setDisplayName(emptyToNull(command.displayName()));
        return issue(entity, invitedByUserId);
    }

    /** The distinct invited groups, each of them a group of the organization. */
    private UUID[] requireGroups(InviteUserCommand command, UUID organizationId) {
        if (command.groupIds().isEmpty()) {
            return new UUID[0];
        }
        if (!command.canManageGroups()) {
            throw new InvitationGroupsForbiddenException();
        }
        var distinct = new LinkedHashSet<>(command.groupIds());
        if (distinct.size() > MAX_GROUPS) {
            throw new IllegalArgumentException("An invitation takes at most " + MAX_GROUPS + " groups");
        }
        distinct.forEach(groupId -> userGroupService.getGroup(groupId, organizationId));
        return distinct.toArray(UUID[]::new);
    }

    private void applyRole(UserInvitationEntity entity, InviteUserCommand command, UUID organizationId) {
        if (command.roleId() != null) {
            var role = roleLookupService.findById(command.roleId(), organizationId)
                    .orElseThrow(() -> new RoleNotFoundException(command.roleId()));
            entity.setRoleId(role.id());
            entity.setRole(role.system() ? UserRoleType.valueOf(role.name()) : null);
        } else if (command.role() != null) {
            entity.setRole(command.role());
            entity.setRoleId(roleLookupService
                    .findByNameInScope(organizationId, command.role().name())
                    .map(r -> r.id()).orElse(null));
        } else {
            throw new IllegalArgumentException("Invitation role is required");
        }
    }

    /** Gives the invitation a fresh token and expiry, saves it and emails the link. */
    private IssuedInvitation issue(UserInvitationEntity entity, UUID invitedByUserId) {
        var token = generateToken();
        entity.setTokenHash(sha256Hex(token));
        entity.setStatus(UserInvitationStatusType.PENDING);
        entity.setExpiresAt(clock.instant().plus(properties.ttl()));
        entity.setInvitedByUserId(invitedByUserId);
        var saved = saveBeforeSending(entity);
        sendInvitationEmail(saved.getOrganizationId(), saved, token);
        return new IssuedInvitation(toView(saved, groupsNamedBy(List.of(saved), saved.getOrganizationId())),
                token);
    }

    /**
     * Writes the row now rather than at commit: two first invitations of one email have no row to
     * lock, so the unique index decides, and it must do so before the second email goes out.
     */
    private UserInvitationEntity saveBeforeSending(UserInvitationEntity entity) {
        try {
            var saved = repository.save(entity);
            repository.flush();
            return saved;
        } catch (DataIntegrityViolationException ex) {
            var cause = ex.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains(PENDING_EMAIL_INDEX)) {
                throw new DuplicatePendingInvitationException();
            }
            throw ex;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<UserInvitationView> list(UUID organizationId, UserInvitationFilter filter,
                                                 PageRequest pageRequest) {
        var pageable = org.springframework.data.domain.PageRequest.of(
                pageRequest.page(), pageRequest.size(), toSpringSort(pageRequest));
        var page = repository.findAll(
                UserInvitationSpecifications.forList(organizationId, filter, clock.instant()), pageable);
        var groups = groupsNamedBy(page.getContent(), organizationId);
        var content = page.getContent().stream().map(entity -> toView(entity, groups)).toList();
        return new PageResponse<>(content, page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    @Override
    @Transactional
    public void revoke(UUID invitationId, UUID organizationId) {
        var entity = repository.findForUpdateByIdAndOrganizationId(invitationId, organizationId)
                .orElseThrow(InvitationNotFoundException::new);
        if (entity.getStatus() == UserInvitationStatusType.ACCEPTED) {
            throw new InvitationAlreadyAcceptedException();
        }
        entity.setStatus(UserInvitationStatusType.REVOKED);
        entity.setRevokedAt(clock.instant());
        repository.save(entity);
    }

    @Override
    @Transactional
    public IssuedInvitation resend(UUID invitationId, UUID organizationId, UUID invitedByUserId) {
        var entity = repository.findForUpdateByIdAndOrganizationId(invitationId, organizationId)
                .orElseThrow(InvitationNotFoundException::new);
        switch (entity.getStatus()) {
            case ACCEPTED -> throw new InvitationAlreadyAcceptedException();
            case REVOKED -> throw new InvitationRevokedException();
            default -> { /* PENDING or EXPIRED → reissue token */ }
        }
        ensureSystemSmtpReady(organizationId);
        return issue(entity, invitedByUserId);
    }

    @Override
    @Transactional(readOnly = true)
    public InvitationPreview previewByToken(String plaintextToken) {
        var entity = acceptable(plaintextToken, repository::findByTokenHash);
        var orgName = organizationLookupService.findNameById(entity.getOrganizationId()).orElse("");
        return new InvitationPreview(
                entity.getEmail(),
                entity.getDisplayName(),
                entity.getRole(),
                roleNameOf(entity),
                orgName,
                entity.getExpiresAt());
    }

    @Override
    @Transactional
    public AcceptedInvitation acceptInvitation(String plaintextToken, String plaintextPassword,
                                               String displayName) {
        if (plaintextPassword == null || plaintextPassword.length() < 8
                || plaintextPassword.length() > 128) {
            throw new IllegalArgumentException("Password must be between 8 and 128 characters");
        }
        var entity = acceptable(plaintextToken, repository::findForUpdateByTokenHash);
        var resolvedDisplayName = emptyToNull(displayName);
        if (resolvedDisplayName == null) {
            resolvedDisplayName = entity.getDisplayName();
        }
        var created = userAdminService.createHumanUser(new CreateUserCommand(
                entity.getOrganizationId(),
                entity.getEmail(),
                resolvedDisplayName,
                passwordEncoder.encode(plaintextPassword),
                entity.getRole(),
                entity.getRoleId(),
                false));
        entity.setStatus(UserInvitationStatusType.ACCEPTED);
        entity.setAcceptedAt(clock.instant());
        repository.save(entity);
        return new AcceptedInvitation(created.id(), entity.getOrganizationId(),
                joinInvitedGroups(entity, created.id()));
    }

    /**
     * Adds the new user to the invited groups that still exist. A deleted group is left out beforehand
     * rather than caught from {@code addMember}: that call joins this transaction, so its exception
     * would roll the acceptance back even when caught. A group deleted between the two calls does roll
     * it back; the link stays valid and the next attempt succeeds.
     */
    private List<UUID> joinInvitedGroups(UserInvitationEntity entity, UUID userId) {
        var organizationId = entity.getOrganizationId();
        var joined = groupsOf(entity, groupsNamedBy(List.of(entity), organizationId)).stream()
                .map(UserInvitationGroupView::id)
                .toList();
        joined.forEach(groupId -> userGroupService.addMember(groupId, userId, organizationId,
                UserGroupMembershipSourceType.MANUAL));
        return joined;
    }

    private UserInvitationEntity acceptable(String plaintextToken,
                                            Function<String, Optional<UserInvitationEntity>> finder) {
        if (plaintextToken == null || plaintextToken.isBlank()) {
            throw new InvitationNotFoundException();
        }
        var entity = finder.apply(sha256Hex(plaintextToken))
                .orElseThrow(InvitationNotFoundException::new);
        return validateAcceptable(entity);
    }

    private UserInvitationEntity validateAcceptable(UserInvitationEntity entity) {
        switch (entity.getStatus()) {
            case ACCEPTED -> throw new InvitationAlreadyAcceptedException();
            case REVOKED -> throw new InvitationRevokedException();
            case EXPIRED -> throw new InvitationExpiredException();
            default -> { /* PENDING falls through */ }
        }
        if (isExpired(entity)) {
            throw new InvitationExpiredException();
        }
        return entity;
    }

    private boolean isExpired(UserInvitationEntity entity) {
        return !entity.getExpiresAt().isAfter(clock.instant());
    }

    private void ensureSystemSmtpReady(UUID organizationId) {
        if (systemSmtpService.resolveSendingConfig(organizationId).isEmpty()) {
            throw new SystemSmtpNotConfiguredForInviteException();
        }
    }

    private void sendInvitationEmail(UUID organizationId, UserInvitationEntity invitation, String token) {
        var orgName = organizationLookupService.findNameById(organizationId).orElse("");
        var acceptUrl = buildAcceptUrl(token);
        var subject = "[AccessFlow] You have been invited to " + (orgName.isBlank() ? "AccessFlow" : orgName);
        var html = renderTemplate(invitation, orgName, acceptUrl);
        try {
            systemSmtpService.sendSystemEmail(organizationId, invitation.getEmail(), subject, html);
        } catch (SystemSmtpNotConfiguredException ex) {
            throw new SystemSmtpNotConfiguredForInviteException();
        }
    }

    private String renderTemplate(UserInvitationEntity invitation, String organizationName, String acceptUrl) {
        var ctx = new Context(Locale.US);
        ctx.setVariable("organizationName", organizationName);
        ctx.setVariable("recipientEmail", invitation.getEmail());
        ctx.setVariable("recipientDisplayName", invitation.getDisplayName());
        ctx.setVariable("role", roleNameOfStatic(invitation));
        ctx.setVariable("acceptUrl", acceptUrl);
        ctx.setVariable("expiresAt", invitation.getExpiresAt());
        return templateEngine.process("email/user-invitation", ctx);
    }

    private String buildAcceptUrl(String token) {
        var base = properties.acceptBaseUrl().toString();
        var trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return trimmed + "/invite/" + token;
    }

    private static Sort toSpringSort(PageRequest pageRequest) {
        var orders = pageRequest.sort().stream()
                .filter(order -> SORTABLE_PROPERTIES.contains(order.property()))
                .map(DefaultUserInvitationService::toSpringOrder)
                .toList();
        var sort = orders.isEmpty() ? Sort.by(Direction.DESC, "createdAt") : Sort.by(orders);
        return sort.getOrderFor("id") == null ? sort.and(Sort.by("id")) : sort;
    }

    private static Sort.Order toSpringOrder(SortOrder order) {
        var dir = order.direction() == SortOrder.Direction.ASC ? Direction.ASC : Direction.DESC;
        return new Sort.Order(dir, order.property());
    }

    private static String generateToken() {
        var bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256Hex(String input) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var hashed = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 missing", ex);
        }
    }

    private static String emptyToNull(String s) {
        if (s == null) {
            return null;
        }
        var trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * The organization's groups, by name, when any of the invitations names one; one lookup however
     * many invitations there are.
     */
    private List<UserInvitationGroupView> groupsNamedBy(List<UserInvitationEntity> invitations,
                                                        UUID organizationId) {
        if (invitations.stream().allMatch(invitation -> invitation.getGroupIds().length == 0)) {
            return List.of();
        }
        return userGroupService.listAll(organizationId).stream()
                .map(group -> new UserInvitationGroupView(group.id(), group.name()))
                .toList();
    }

    private static List<UserInvitationGroupView> groupsOf(UserInvitationEntity entity,
                                                          List<UserInvitationGroupView> existing) {
        var invited = Set.copyOf(List.of(entity.getGroupIds()));
        return existing.stream().filter(group -> invited.contains(group.id())).toList();
    }

    private UserInvitationStatusType statusOf(UserInvitationEntity entity) {
        return entity.getStatus() == UserInvitationStatusType.PENDING && isExpired(entity)
                ? UserInvitationStatusType.EXPIRED : entity.getStatus();
    }

    private UserInvitationView toView(UserInvitationEntity entity, List<UserInvitationGroupView> existing) {
        return new UserInvitationView(
                entity.getId(),
                entity.getOrganizationId(),
                entity.getEmail(),
                entity.getDisplayName(),
                entity.getRole(),
                entity.getRoleId(),
                roleNameOf(entity),
                statusOf(entity),
                entity.getExpiresAt(),
                entity.getAcceptedAt(),
                entity.getRevokedAt(),
                entity.getInvitedByUserId(),
                entity.getCreatedAt(),
                List.of(entity.getGroupIds()),
                groupsOf(entity, existing));
    }

    /** The invitation's role NAME: the enum name for system roles, else the role row's name. */
    private String roleNameOf(UserInvitationEntity entity) {
        if (entity.getRole() != null) {
            return entity.getRole().name();
        }
        if (entity.getRoleId() != null) {
            return roleLookupService.findById(entity.getRoleId(), entity.getOrganizationId())
                    .map(r -> r.name()).orElse(null);
        }
        return null;
    }

    private String roleNameOfStatic(UserInvitationEntity entity) {
        var name = roleNameOf(entity);
        return name != null ? name : "";
    }
}
