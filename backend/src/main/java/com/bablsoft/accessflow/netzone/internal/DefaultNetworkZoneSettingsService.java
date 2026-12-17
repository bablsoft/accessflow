package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.netzone.api.NetworkZoneRule;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettings;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsChange;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsConcurrentUpdateException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsInvalidException;
import com.bablsoft.accessflow.netzone.api.NetworkZoneSettingsService;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Settings CRUD plus the per-organization compiled view that request classification reads. The
 * compiled view is cached briefly and evicted after this replica's own writes commit; another
 * replica picks a change up within {@link #CACHE_TTL}.
 */
@Service
@Slf4j
class DefaultNetworkZoneSettingsService implements NetworkZoneSettingsService {

    static final Duration CACHE_TTL = Duration.ofSeconds(30);
    private static final TypeReference<List<ZoneDocument>> ZONE_LIST = new TypeReference<>() {
    };

    private final NetworkZoneSettingsRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();

    DefaultNetworkZoneSettingsService(NetworkZoneSettingsRepository repository, ObjectMapper objectMapper,
                                      Clock clock) {
        this.repository = repository;
        this.objectMapper = objectMapper;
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
    public NetworkZoneSettingsChange update(UUID organizationId, NetworkZoneSettings settings, UUID actorUserId) {
        var normalized = normalize(settings);
        CompiledNetworkZones.compile(normalized);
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
        } catch (OptimisticLockingFailureException | DataIntegrityViolationException ex) {
            // Two saves that both passed the version check; or two first saves racing on the
            // one-row-per-organization unique index. The loser re-reads and tries again.
            throw new NetworkZoneSettingsConcurrentUpdateException();
        }
        evictAfterCommit(organizationId);
        log.info("Network zone settings changed for organization {} by user {}: enabled={}, "
                        + "restrictAdmins={}, zones={}", organizationId, actorUserId,
                normalized.enabled(), normalized.restrictAdmins(), normalized.zones().size());
        return new NetworkZoneSettingsChange(previous, toSettings(saved));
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
        CompiledNetworkZones compiled;
        try {
            compiled = CompiledNetworkZones.compile(get(organizationId));
        } catch (NetworkZoneSettingsInvalidException | JacksonException ex) {
            log.error("Stored network zone settings for organization {} are invalid; denying all "
                    + "datasources until they are fixed: {}", organizationId, ex.getMessage());
            compiled = CompiledNetworkZones.compile(
                    new NetworkZoneSettings(true, true, List.of(), List.of(), List.of(), null, null));
        }
        cache.put(organizationId, new Cached(compiled, now.plus(CACHE_TTL)));
        return compiled;
    }

    /**
     * Drop the cached view once the write is visible, never before: evicting inside the
     * transaction would let a concurrent request re-cache the old row for another full TTL.
     */
    private void evictAfterCommit(UUID organizationId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            cache.remove(organizationId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cache.remove(organizationId);
            }
        });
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
