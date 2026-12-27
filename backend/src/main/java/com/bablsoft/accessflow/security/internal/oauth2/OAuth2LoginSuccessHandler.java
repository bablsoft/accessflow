package com.bablsoft.accessflow.security.internal.oauth2;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.ExternalLocalAccountConflictException;
import com.bablsoft.accessflow.core.api.InactiveUserException;
import com.bablsoft.accessflow.core.api.OrganizationLookupService;
import com.bablsoft.accessflow.core.api.ServiceAccountUserException;
import com.bablsoft.accessflow.core.api.UserGroupService;
import com.bablsoft.accessflow.core.api.UserProvisioningService;
import com.bablsoft.accessflow.security.api.OAuth2ConfigService;
import com.bablsoft.accessflow.security.api.OAuth2ConfigView;
import com.bablsoft.accessflow.security.api.OAuth2ProviderType;
import com.bablsoft.accessflow.security.internal.SignInUserAgent;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Runs after a provider callback completes. Extracts identity from the userinfo claims, enforces
 * the per-provider {@code allowed_email_domains} / {@code allowed_organizations} allowlists if
 * configured, performs JIT user provisioning, mints a one-time exchange code in Redis, and
 * redirects the browser to the frontend callback URL with that code. The frontend swaps the code
 * for an AccessFlow JWT pair via {@code POST /api/v1/auth/oauth2/exchange}.
 */
@Component
@RequiredArgsConstructor
public class OAuth2LoginSuccessHandler implements AuthenticationSuccessHandler {

    private static final Logger log = LoggerFactory.getLogger(OAuth2LoginSuccessHandler.class);

    private final UserProvisioningService userProvisioningService;
    private final OAuth2ConfigService oauth2ConfigService;
    private final OrganizationLookupService organizationLookupService;
    private final OAuth2ExchangeCodeStore exchangeCodeStore;
    private final OAuth2AuthorizedClientService authorizedClientService;
    private final OAuth2EmailResolver emailResolver;
    private final OAuth2MembershipResolver membershipResolver;
    private final OAuth2RedirectProperties properties;
    private final AuditLogService auditLogService;
    private final UserGroupService userGroupService;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request,
                                        HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        if (!(authentication instanceof OAuth2AuthenticationToken token)) {
            redirectWithError(response, "OAUTH2_UNEXPECTED_AUTH");
            return;
        }

        var registrationId = token.getAuthorizedClientRegistrationId();
        OAuth2ProviderType provider;
        try {
            provider = OAuth2ProviderType.valueOf(registrationId.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            redirectWithError(response, "OAUTH2_UNKNOWN_PROVIDER");
            return;
        }

        var accessToken = resolveAccessToken(token);
        var attributes = token.getPrincipal().getAttributes();
        var organizationId = organizationLookupService.singleOrganization();
        var config = oauth2ConfigService.getOrDefault(organizationId, provider);
        var resolved = emailResolver.resolve(
                provider, attributes, accessToken,
                config.emailAttribute(), config.displayNameAttribute(), config.emailVerifiedAttribute(),
                config.baseUrl());

        if (resolved.email() == null || resolved.email().isBlank()) {
            redirectWithError(response, "OAUTH2_EMAIL_MISSING");
            return;
        }
        if (Boolean.FALSE.equals(resolved.emailVerified())) {
            redirectWithError(response, "OAUTH2_EMAIL_UNVERIFIED");
            return;
        }

        if (!emailDomainAllowed(config, resolved.email())) {
            log.info("OAuth2 login refused — email {} domain not in allowlist for provider {}",
                    resolved.email(), provider);
            redirectWithError(response, "OAUTH2_EMAIL_DOMAIN_NOT_ALLOWED");
            return;
        }
        var memberships = resolveMemberships(config, provider, attributes, accessToken);
        if (!organizationAllowed(config, memberships)) {
            log.info("OAuth2 login refused — user {} not a member of any allowed organization for provider {}",
                    resolved.email(), provider);
            redirectWithError(response, "OAUTH2_ORG_NOT_ALLOWED");
            return;
        }

        try {
            var user = userProvisioningService.findOrProvision(
                    organizationId,
                    resolved.email(),
                    resolved.displayName(),
                    AuthProviderType.OAUTH2,
                    config.defaultRole());
            syncGroups(user.id(), organizationId, config, memberships);
            var code = exchangeCodeStore.issue(user.id());
            recordAudit(user.id(), organizationId, provider, request);
            SecurityContextHolder.clearContext();
            redirectWithCode(response, code);
        } catch (ServiceAccountUserException ex) {
            // #869: an IdP that owns a bot's email must not mint it an interactive session.
            // Refused before group sync, the exchange code and the USER_LOGIN audit row.
            log.info("OAuth2 login refused — {} is a service account", ex.email());
            redirectWithError(response, "SERVICE_ACCOUNT_SIGN_IN_BLOCKED");
        } catch (ExternalLocalAccountConflictException ex) {
            log.info("OAuth2 login refused — email {} bound to LOCAL account", ex.email());
            redirectWithError(response, "OAUTH2_LOCAL_EMAIL_CONFLICT");
        } catch (InactiveUserException ex) {
            log.info("OAuth2 login refused — inactive user for email {}", ex.email());
            redirectWithError(response, "ACCOUNT_DISABLED");
        }
    }

    private boolean emailDomainAllowed(OAuth2ConfigView config, String email) {
        var allowed = config.allowedEmailDomains();
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        var at = email.indexOf('@');
        if (at < 0 || at == email.length() - 1) {
            return false;
        }
        var domain = email.substring(at + 1).toLowerCase(Locale.ROOT);
        for (var entry : allowed) {
            if (entry != null && entry.equalsIgnoreCase(domain)) {
                return true;
            }
        }
        return false;
    }

    private java.util.Set<String> resolveMemberships(OAuth2ConfigView config,
                                                     OAuth2ProviderType provider,
                                                     java.util.Map<String, Object> attributes,
                                                     String accessToken) {
        boolean needAllowlistCheck = config.allowedOrganizations() != null
                && !config.allowedOrganizations().isEmpty();
        boolean needGroupMapping = config.groupMappings() != null
                && !config.groupMappings().isEmpty();
        if (!needAllowlistCheck && !needGroupMapping) {
            return java.util.Set.of();
        }
        return membershipResolver.resolveOrganizations(
                provider, attributes, accessToken, config.groupsAttribute(), config.baseUrl());
    }

    private boolean organizationAllowed(OAuth2ConfigView config,
                                        java.util.Set<String> memberships) {
        var allowed = config.allowedOrganizations();
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        for (var entry : allowed) {
            if (entry != null && memberships.contains(entry)) {
                return true;
            }
        }
        return false;
    }

    private void syncGroups(UUID userId, UUID organizationId, OAuth2ConfigView config,
                            Set<String> claimValues) {
        try {
            var mappings = config.groupMappings();
            if (mappings == null || mappings.isEmpty()) {
                userGroupService.syncIdpMemberships(userId, organizationId, Set.of());
                return;
            }
            var resolved = new LinkedHashSet<UUID>();
            for (String claim : claimValues) {
                var mapped = mappings.get(claim);
                if (mapped == null) {
                    continue;
                }
                try {
                    resolved.add(UUID.fromString(mapped));
                } catch (IllegalArgumentException ex) {
                    log.warn("OAuth2 group mapping for claim '{}' is not a valid UUID: {}", claim,
                            mapped);
                }
            }
            userGroupService.syncIdpMemberships(userId, organizationId, resolved);
        } catch (RuntimeException ex) {
            log.error("Failed to sync OAuth2 group memberships for user {}", userId, ex);
        }
    }

    private String resolveAccessToken(OAuth2AuthenticationToken token) {
        var client = authorizedClientService.loadAuthorizedClient(
                token.getAuthorizedClientRegistrationId(), token.getName());
        return client != null && client.getAccessToken() != null
                ? client.getAccessToken().getTokenValue()
                : null;
    }

    private void redirectWithCode(HttpServletResponse response, String code) throws IOException {
        var uri = UriComponentsBuilder.fromUriString(properties.frontendCallbackUrl())
                .queryParam("code", code)
                .build(true)
                .toUriString();
        response.sendRedirect(uri);
    }

    private void redirectWithError(HttpServletResponse response, String error) throws IOException {
        var encoded = URLEncoder.encode(error, StandardCharsets.UTF_8);
        var uri = UriComponentsBuilder.fromUriString(properties.frontendCallbackUrl())
                .queryParam("error", encoded)
                .build(true)
                .toUriString();
        response.sendRedirect(uri);
    }

    private void recordAudit(java.util.UUID userId, java.util.UUID organizationId,
                             OAuth2ProviderType provider, HttpServletRequest request) {
        // Read ahead of the block below: what the request holds must not be able to cost the row.
        var ipAddress = request.getRemoteAddr();
        var userAgent = SignInUserAgent.of(request);
        try {
            var metadata = new HashMap<String, Object>();
            if (userAgent.refused()) {
                log.warn("OAuth2 sign-in of user {} sent a User-Agent header the firewall refuses; "
                        + "none is recorded with the sign-in", userId);
                metadata.put(SignInUserAgent.REFUSED_METADATA_KEY, true);
            }
            metadata.put("provider", provider.name());
            auditLogService.record(new AuditEntry(
                    AuditAction.USER_LOGIN,
                    AuditResourceType.USER,
                    userId,
                    organizationId,
                    userId,
                    metadata,
                    ipAddress,
                    userAgent.value()));
        } catch (RuntimeException ex) {
            log.error("Audit write failed for OAuth2 login user {}", userId, ex);
        }
    }
}
