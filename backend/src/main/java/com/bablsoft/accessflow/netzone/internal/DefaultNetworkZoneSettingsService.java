package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.api.RequestAuditContext;
import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsChange;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsWarning;
import com.bablsoft.accessflow.netzone.internal.persistence.entity.NetworkZoneSettingsEntity;
import com.bablsoft.accessflow.netzone.internal.persistence.repo.NetworkZoneSettingsRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Settings CRUD plus the per-organization compiled view that request classification reads. The
 * compiled view is cached briefly and evicted after this replica's own writes commit; another
 * replica picks a change up within {@link #CACHE_TTL}. A reader that loaded the old row just before
 * a commit cannot put it back afterwards: every eviction bumps a per-organization generation, and a
 * load is cached only if the generation it started under is still current.
 */
@Service
@Slf4j
class DefaultNetworkZoneSettingsService implements NetworkZoneSettingsService {

    static final Duration CACHE_TTL = Duration.ofSeconds(30);
    static final String ORGANIZATION_UNIQUE_CONSTRAINT = "uq_network_zone_settings_organization";
    private static final TypeReference<List<ZoneDocument>> ZONE_LIST = new TypeReference<>() {
    };

    private final NetworkZoneSettingsRepository repository;
    private final ObjectMapper objectMapper;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> generations = new ConcurrentHashMap<>();

    DefaultNetworkZoneSettingsService(NetworkZoneSettingsRepository repository, ObjectMapper objectMapper,
                                      AuditLogService auditLogService, Clock clock) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.auditLogService = auditLogService;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public NetworkZoneSettings get(UUID organizationId) {
        return repository.findByOrganizationId(organizationId)
                .map(this::toSettings)
                .orElseGet(NetworkZoneSettings::defaults);
    }

    @Override
    @Transactional
    public NetworkZoneSettingsChange update(UUID organizationId, NetworkZoneSettings settings, UUID actorUserId,
                                            RequestAuditContext auditContext) {
        var normalized = normalize(settings);
        var compiled = CompiledNetworkZones.compile(normalized);
        var existing = repository.findByOrganizationId(organizationId);
        var expected = settings.version();
        if (existing.isPresent() ? expected == null || existing.get().getVersion() != expected : expected != null) {
            throw new NetworkZoneSettingsConcurrentUpdateException();
        }
        var previous = existing.map(this::toSettings).orElseGet(NetworkZoneSettings::defaults);
        var now = clock.instant();
        var entity = existing.orElseGet(() -> {
            var created = new NetworkZoneSettingsEntity();
            created.setId(UUID.randomUUID());
            created.setOrganizationId(organizationId);
            created.setCreatedAt(now);
            return created;
        });
        entity.setEnabled(normalized.enabled());
        entity.setRestrictAdmins(normalized.restrictAdmins());
        entity.setTrustedProxies(normalized.trustedProxies().toArray(String[]::new));
        entity.setZones(objectMapper.writeValueAsString(
                normalized.zones().stream().map(ZoneDocument::from).toList()));
        entity.setUnmatchedEnvironments(normalized.unmatchedEnvironments().toArray(String[]::new));
        entity.setUpdatedBy(actorUserId);
        entity.setUpdatedAt(now);
        NetworkZoneSettingsEntity saved;
        try {
            saved = repository.saveAndFlush(entity);
        } catch (OptimisticLockingFailureException ex) {
            // Two saves that both passed the version check. The loser re-reads and tries again.
            throw new NetworkZoneSettingsConcurrentUpdateException();
        } catch (DataIntegrityViolationException ex) {
            // Only two first saves racing on the one-row-per-organization constraint are a
            // concurrent update; any other violation keeps its own identity.
            var cause = ex.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains(ORGANIZATION_UNIQUE_CONSTRAINT)) {
                throw new NetworkZoneSettingsConcurrentUpdateException();
            }
            throw ex;
        }
        var warnings = compiled.warnings();
        var change = new NetworkZoneSettingsChange(previous, toSettings(saved), warnings);
        // Before the commit on purpose: a change that can widen access must not commit without
        // its audit row, so a failed audit write rolls the save back. The audit log commits on its
        // own connection, so a save that then fails at commit is recorded as reverted.
        audit(organizationId, actorUserId, auditContext, change);
        recordRevertOnRollback(organizationId, actorUserId, auditContext, change.current());
        evictAfterCommit(organizationId);
        if (!warnings.isEmpty()) {
            log.warn("Organization {} trusts very broad proxy ranges {}: any host in them can choose a "
                    + "client address for network zones", organizationId,
                    warnings.stream().map(NetworkZoneSettingsWarning::value).toList());
        }
        log.info("Network zone settings changed for organization {} by user {}: enabled={}, "
                        + "restrictAdmins={}, zones={}", organizationId, actorUserId,
                normalized.enabled(), normalized.restrictAdmins(), normalized.zones().size());
        return change;
    }

    @Override
    public List<NetworkZoneSettingsWarning> warnings(NetworkZoneSettings settings) {
        try {
            return CompiledNetworkZones.compile(normalize(settings)).warnings();
        } catch (NetworkZoneSettingsInvalidException ex) {
            // A stored row that no longer compiles already denies everything; there is no
            // accepted configuration to warn about.
            return List.of();
        }
    }

    private void audit(UUID organizationId, UUID actorUserId, RequestAuditContext auditContext,
                       NetworkZoneSettingsChange change) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("before", snapshot(change.previous()));
        metadata.put("after", snapshot(change.current()));
        auditLogService.record(new AuditEntry(AuditAction.NETWORK_ZONE_SETTINGS_UPDATED,
                AuditResourceType.NETWORK_ZONE_SETTINGS, organizationId, organizationId, actorUserId, metadata,
                auditContext == null ? null : auditContext.ipAddress(),
                auditContext == null ? null : auditContext.userAgent()));
    }

    /**
     * The audit log is append-only, so an {@code UPDATED} row for a save that rolled back is
     * answered by a {@code REVERTED} row carrying the settings that did not take effect. A commit
     * reported as unknown writes no row, since either answer could be false; it is logged. A
     * connection lost during {@code COMMIT} is reported as a rollback, although the server may have
     * committed: the stored settings decide then, not the row.
     */
    private void recordRevertOnRollback(UUID organizationId, UUID actorUserId, RequestAuditContext auditContext,
                                        NetworkZoneSettings attempted) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_UNKNOWN) {
                    // The commit may or may not have landed; a REVERTED row could itself be false.
                    log.error("Network zone settings save for organization {} by user {} ended in an unknown "
                            + "state after its audit row was written; check whether the change took effect",
                            organizationId, actorUserId);
                    return;
                }
                if (status != STATUS_ROLLED_BACK) {
                    return;
                }
                Map<String, Object> metadata = new HashMap<>();
                metadata.put("attempted", snapshot(attempted));
                try {
                    auditLogService.record(new AuditEntry(AuditAction.NETWORK_ZONE_SETTINGS_UPDATE_REVERTED,
                            AuditResourceType.NETWORK_ZONE_SETTINGS, organizationId, organizationId, actorUserId,
                            metadata, auditContext == null ? null : auditContext.ipAddress(),
                            auditContext == null ? null : auditContext.userAgent()));
                } catch (RuntimeException ex) {
                    // Nothing can be rolled back any more; the caller already sees the failed save.
                    log.error("Network zone settings save for organization {} rolled back after its audit "
                            + "row was written, and the revert could not be audited", organizationId, ex);
                }
            }
        });
    }

    /** The whole effective configuration, so the audit trail can say who widened or narrowed what. */
    private static Map<String, Object> snapshot(NetworkZoneSettings settings) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("enabled", settings.enabled());
        values.put("restrict_admins", settings.restrictAdmins());
        values.put("trusted_proxies", settings.trustedProxies());
        values.put("zones", settings.zones().stream()
                .map(z -> Map.of("name", z.name(), "cidrs", z.cidrs(), "environments", z.environments()))
                .toList());
        values.put("unmatched_environments", settings.unmatchedEnvironments());
        return values;
    }

    /**
     * The organization's compiled settings. A stored row that no longer compiles is treated as
     * enabled with nothing reachable, so a bad row fails closed instead of lifting the restriction.
     */
    CompiledNetworkZones compiled(UUID organizationId) {
        var now = clock.instant();
        var hit = cache.get(organizationId);
        if (hit != null && hit.expiresAt().isAfter(now)) {
            return hit.zones();
        }
        long generation = generations.getOrDefault(organizationId, 0L);
        CompiledNetworkZones compiled;
        try {
            compiled = CompiledNetworkZones.compile(get(organizationId));
        } catch (NetworkZoneSettingsInvalidException | JacksonException ex) {
            log.error("Stored network zone settings for organization {} are invalid; denying all "
                    + "datasources until they are fixed: {}", organizationId, ex.getMessage());
            compiled = CompiledNetworkZones.compile(
                    new NetworkZoneSettings(true, true, List.of(), List.of(), List.of(), null, null));
        }
        var loaded = new Cached(compiled, now.plus(CACHE_TTL));
        cache.compute(organizationId, (id, current) ->
                generations.getOrDefault(id, 0L) == generation ? loaded : current);
        return compiled;
    }

    /**
     * Drop the cached view once the write is visible, never before: evicting inside the
     * transaction would let a concurrent request re-cache the old row for another full TTL.
     */
    private void evictAfterCommit(UUID organizationId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            evict(organizationId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                evict(organizationId);
            }
        });
    }

    private void evict(UUID organizationId) {
        generations.merge(organizationId, 1L, Long::sum);
        cache.remove(organizationId);
    }

    private NetworkZoneSettings toSettings(NetworkZoneSettingsEntity entity) {
        var zones = objectMapper.readValue(entity.getZones(), ZONE_LIST).stream()
                .map(z -> new NetworkZoneRule(z.name(), z.cidrs(), z.environments()))
                .toList();
        return new NetworkZoneSettings(entity.isEnabled(), entity.isRestrictAdmins(),
                Arrays.asList(entity.getTrustedProxies()), zones,
                Arrays.asList(entity.getUnmatchedEnvironments()), entity.getUpdatedAt(), entity.getVersion());
    }

    private static NetworkZoneSettings normalize(NetworkZoneSettings s) {
        var zones = s.zones().stream()
                .map(z -> new NetworkZoneRule(z.name() == null ? null : z.name().trim(), trimmed(z.cidrs()),
                        upper(z.environments())))
                .toList();
        return new NetworkZoneSettings(s.enabled(), s.restrictAdmins(), trimmed(s.trustedProxies()), zones,
                upper(s.unmatchedEnvironments()), s.updatedAt(), s.version());
    }

    private static List<String> trimmed(List<String> values) {
        return values.stream().filter(v -> v != null && !v.isBlank()).map(String::trim).distinct().toList();
    }

    private static List<String> upper(List<String> values) {
        return trimmed(values).stream().map(v -> v.toUpperCase(Locale.ROOT)).distinct().toList();
    }

    /** Stored JSON shape of one zone, kept apart from the api record so the api can evolve. */
    record ZoneDocument(String name, List<String> cidrs, List<String> environments) {

        static ZoneDocument from(NetworkZoneRule rule) {
            return new ZoneDocument(rule.name(), rule.cidrs(), rule.environments());
        }
    }

    private record Cached(CompiledNetworkZones zones, Instant expiresAt) {
    }
}
