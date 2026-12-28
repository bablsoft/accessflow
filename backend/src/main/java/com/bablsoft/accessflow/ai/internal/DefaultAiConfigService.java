package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.ai.api.AiConfigEndpointRequiredException;
import com.bablsoft.accessflow.ai.api.AiConfigInUseException;
import com.bablsoft.accessflow.ai.api.AiConfigInvalidPromptException;
import com.bablsoft.accessflow.ai.api.AiConfigModelCommand;
import com.bablsoft.accessflow.ai.api.AiConfigModelView;
import com.bablsoft.accessflow.ai.api.AiConfigNameAlreadyExistsException;
import com.bablsoft.accessflow.ai.api.AiConfigNotFoundException;
import com.bablsoft.accessflow.ai.api.AiConfigOrchestrationInvalidException;
import com.bablsoft.accessflow.ai.api.AiConfigProviderInvalidException;
import com.bablsoft.accessflow.ai.api.AiConfigRagInvalidException;
import com.bablsoft.accessflow.ai.api.AiConfigSecretRequiredException;
import com.bablsoft.accessflow.ai.api.AiConfigService;
import com.bablsoft.accessflow.ai.api.AiConfigView;
import com.bablsoft.accessflow.ai.api.CreateAiConfigCommand;
import com.bablsoft.accessflow.ai.api.UpdateAiConfigCommand;
import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigEntity;
import com.bablsoft.accessflow.ai.internal.persistence.entity.AiConfigModelEntity;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigModelRepository;
import com.bablsoft.accessflow.ai.internal.config.RagProperties;
import com.bablsoft.accessflow.ai.internal.persistence.repo.AiConfigRepository;
import com.bablsoft.accessflow.core.api.AiProviderCapabilities;
import com.bablsoft.accessflow.core.api.AiProviderType;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.core.api.RagStoreType;
import com.bablsoft.accessflow.core.api.VotingStrategy;
import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class DefaultAiConfigService implements AiConfigService {

    static final String DEFAULT_LANGFUSE_PROMPT_LABEL = "production";
    private static final TypeReference<List<String>> PATTERN_LIST = new TypeReference<>() { };

    private final AiConfigRepository repository;
    private final AiConfigModelRepository modelRepository;
    private final CredentialEncryptionService encryptionService;
    private final DatasourceLookupService datasourceLookupService;
    private final ApplicationEventPublisher eventPublisher;
    private final SystemPromptRenderer promptRenderer;
    private final ObjectMapper objectMapper;
    private final RagProperties ragProperties;

    @Override
    @Transactional(readOnly = true)
    public List<AiConfigView> list(UUID organizationId) {
        var entities = repository.findAllByOrganizationIdOrderByNameAsc(organizationId);
        if (entities.isEmpty()) {
            return List.of();
        }
        var ids = new HashSet<UUID>(entities.size());
        for (var e : entities) {
            ids.add(e.getId());
        }
        var counts = datasourceLookupService.countsByAiConfigIds(ids, organizationId);
        return entities.stream()
                .map(e -> toView(e, counts.getOrDefault(e.getId(), 0), List.of(),
                        parseGuardrails(e.getGuardrailPatterns())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public AiConfigView get(UUID id, UUID organizationId) {
        var entity = loadInOrganization(id, organizationId);
        return toView(entity, inUseCount(entity), loadModelViews(entity.getId()),
                parseGuardrails(entity.getGuardrailPatterns()));
    }

    @Override
    @Transactional
    public AiConfigView create(UUID organizationId, CreateAiConfigCommand command) {
        var trimmedName = trim(command.name());
        if (trimmedName == null || trimmedName.isBlank()) {
            throw new IllegalArgumentException("AI config name is required");
        }
        if (repository.existsByOrganizationIdAndNameIgnoreCase(organizationId, trimmedName)) {
            throw new AiConfigNameAlreadyExistsException(trimmedName);
        }
        var entity = new AiConfigEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(organizationId);
        entity.setName(trimmedName);
        entity.setProvider(command.provider());
        entity.setModel(command.model());
        entity.setEndpoint(blankToNull(command.endpoint()));
        if (command.apiKey() != null && !command.apiKey().isBlank()) {
            entity.setApiKeyEncrypted(encryptionService.encrypt(command.apiKey()));
        }
        if (command.timeoutMs() != null) {
            entity.setTimeoutMs(command.timeoutMs());
        }
        if (command.maxPromptTokens() != null) {
            entity.setMaxPromptTokens(command.maxPromptTokens());
        }
        if (command.maxCompletionTokens() != null) {
            entity.setMaxCompletionTokens(command.maxCompletionTokens());
        }
        entity.setSystemPromptTemplate(blankToNull(command.systemPromptTemplate()));
        entity.setLangfusePromptName(blankToNull(command.langfusePromptName()));
        entity.setLangfusePromptLabel(blankToNull(command.langfusePromptLabel()));
        normalizeLangfusePrompt(entity);
        entity.setRagEnabled(Boolean.TRUE.equals(command.ragEnabled()));
        entity.setRagStoreType(command.ragStoreType());
        if (command.ragTopK() != null) {
            entity.setRagTopK(command.ragTopK());
        }
        if (command.ragSimilarityThreshold() != null) {
            entity.setRagSimilarityThreshold(command.ragSimilarityThreshold());
        }
        entity.setRagEndpoint(blankToNull(command.ragEndpoint()));
        entity.setRagCollection(blankToNull(command.ragCollection()));
        if (command.ragApiKey() != null && !command.ragApiKey().isBlank()) {
            entity.setRagApiKeyEncrypted(encryptionService.encrypt(command.ragApiKey()));
        }
        entity.setEmbeddingProvider(command.embeddingProvider());
        entity.setEmbeddingModel(blankToNull(command.embeddingModel()));
        entity.setEmbeddingEndpoint(blankToNull(command.embeddingEndpoint()));
        entity.setEmbeddingDimensions(clearingSentinel(command.embeddingDimensions()));
        if (command.embeddingApiKey() != null && !command.embeddingApiKey().isBlank()) {
            entity.setEmbeddingApiKeyEncrypted(encryptionService.encrypt(command.embeddingApiKey()));
        }
        applyOrchestration(entity, command.orchestrationEnabled(), command.votingStrategy(),
                command.votingWeight(), command.guardrailPatterns());
        entity.setFallbackPriority(normalizeFallbackPriority(command.fallbackPriority()));
        var now = Instant.now();
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        requireChatCapableProvider(entity);
        requireEndpointForOpenAiCompatible(entity);
        requireSqlPlaceholder(entity);
        validateRag(entity);
        var saved = repository.save(entity);
        replaceModels(saved.getId(), command.models());
        return toView(saved, 0, loadModelViews(saved.getId()),
                parseGuardrails(saved.getGuardrailPatterns()));
    }

    @Override
    @Transactional
    public AiConfigView update(UUID id, UUID organizationId, UpdateAiConfigCommand command) {
        var entity = loadInOrganization(id, organizationId);
        var oldProvider = entity.getProvider();
        var oldModel = entity.getModel();
        var oldCiphertext = entity.getApiKeyEncrypted();
        var oldPrompt = entity.getSystemPromptTemplate();
        var oldLangfusePromptName = entity.getLangfusePromptName();
        var oldLangfusePromptLabel = entity.getLangfusePromptLabel();
        var oldRagFingerprint = RagFingerprint.of(entity);
        var oldOrchFingerprint = OrchestrationFingerprint.of(entity);
        var oldKeyTargets = KeyTargets.of(entity);
        if (command.name() != null) {
            var trimmedName = trim(command.name());
            if (trimmedName == null || trimmedName.isBlank()) {
                throw new IllegalArgumentException("AI config name must not be blank");
            }
            if (!trimmedName.equalsIgnoreCase(entity.getName())
                    && repository.existsByOrganizationIdAndNameIgnoreCaseAndIdNot(organizationId, trimmedName, id)) {
                throw new AiConfigNameAlreadyExistsException(trimmedName);
            }
            entity.setName(trimmedName);
        }
        if (command.provider() != null) {
            entity.setProvider(command.provider());
        }
        if (command.model() != null) {
            entity.setModel(command.model());
        }
        if (command.endpoint() != null) {
            entity.setEndpoint(blankToNull(command.endpoint()));
        }
        applyApiKey(entity, command.apiKey());
        if (command.timeoutMs() != null) {
            entity.setTimeoutMs(command.timeoutMs());
        }
        if (command.maxPromptTokens() != null) {
            entity.setMaxPromptTokens(command.maxPromptTokens());
        }
        if (command.maxCompletionTokens() != null) {
            entity.setMaxCompletionTokens(command.maxCompletionTokens());
        }
        if (command.systemPromptTemplate() != null) {
            entity.setSystemPromptTemplate(blankToNull(command.systemPromptTemplate()));
        }
        if (command.langfusePromptName() != null) {
            entity.setLangfusePromptName(blankToNull(command.langfusePromptName()));
        }
        if (command.langfusePromptLabel() != null) {
            entity.setLangfusePromptLabel(blankToNull(command.langfusePromptLabel()));
        }
        normalizeLangfusePrompt(entity);
        applyRagUpdate(entity, command);
        applyOrchestrationUpdate(entity, command);
        if (command.fallbackPriority() != null) {
            entity.setFallbackPriority(normalizeFallbackPriority(command.fallbackPriority()));
        }
        entity.setUpdatedAt(Instant.now());
        requireKeysForChangedTargets(oldKeyTargets, entity, command);
        requireChatCapableProvider(entity);
        requireEndpointForOpenAiCompatible(entity);
        requireSqlPlaceholder(entity);
        validateRag(entity);
        requireKeysForMovedMembers(entity.getId(), command.models());
        var saved = repository.save(entity);
        var modelsChanged = command.models() != null;
        if (modelsChanged) {
            replaceModels(saved.getId(), command.models());
        }
        var apiKeyChanged = !Objects.equals(oldCiphertext, saved.getApiKeyEncrypted());
        var langfusePromptChanged = !Objects.equals(oldLangfusePromptName, saved.getLangfusePromptName())
                || !Objects.equals(oldLangfusePromptLabel, saved.getLangfusePromptLabel());
        var promptChanged = !Objects.equals(oldPrompt, saved.getSystemPromptTemplate())
                || langfusePromptChanged;
        var ragChanged = !oldRagFingerprint.equals(RagFingerprint.of(saved));
        var orchestrationChanged = !oldOrchFingerprint.equals(OrchestrationFingerprint.of(saved))
                || modelsChanged;
        if (oldProvider != saved.getProvider()
                || !Objects.equals(oldModel, saved.getModel())
                || apiKeyChanged
                || promptChanged
                || ragChanged
                || orchestrationChanged
                || hasConnectivityChange(command)) {
            eventPublisher.publishEvent(new AiConfigUpdatedEvent(
                    saved.getId(), oldProvider, saved.getProvider(),
                    oldModel, saved.getModel(), apiKeyChanged, promptChanged, ragChanged,
                    orchestrationChanged));
        }
        return toView(saved, inUseCount(saved), loadModelViews(saved.getId()),
                parseGuardrails(saved.getGuardrailPatterns()));
    }

    @Override
    @Transactional
    public void delete(UUID id, UUID organizationId) {
        var entity = loadInOrganization(id, organizationId);
        // A datasource of another organization that carries the id is not among them and does
        // not block: the foreign key clears the id on it (ON DELETE SET NULL), and the lookup
        // names it in the server log when it finds no use.
        var refs = datasourceLookupService.findRefsByAiConfigId(entity.getId(),
                entity.getOrganizationId());
        if (!refs.isEmpty()) {
            var converted = refs.stream()
                    .map(r -> new AiConfigInUseException.DatasourceRef(r.id(), r.name()))
                    .toList();
            throw new AiConfigInUseException(entity.getId(), converted);
        }
        modelRepository.deleteByAiConfigId(entity.getId());
        repository.delete(entity);
        eventPublisher.publishEvent(new AiConfigDeletedEvent(entity.getId()));
    }

    @Override
    public String defaultSystemPromptTemplate() {
        return promptRenderer.defaultTemplate();
    }

    private static void requireEndpointForOpenAiCompatible(AiConfigEntity entity) {
        if (AiProviderCapabilities.requiresEndpoint(entity.getProvider())
                && (entity.getEndpoint() == null || entity.getEndpoint().isBlank())) {
            throw new AiConfigEndpointRequiredException();
        }
    }

    /**
     * The row's own {@code provider} drives query analysis, so it must be chat-capable. Voyage is
     * embeddings-only and belongs in {@code embedding_provider} instead (AF-918). {@code bootstrap}'s
     * reconciler writes through this same service, so it inherits the guard.
     */
    private static void requireChatCapableProvider(AiConfigEntity entity) {
        if (!AiProviderCapabilities.supportsChat(entity.getProvider())) {
            throw new AiConfigProviderInvalidException("error.ai_config.provider_not_chat_capable");
        }
    }

    /**
     * A Langfuse prompt name always carries a label (defaulting to {@code "production"}); clearing
     * the name clears the label too.
     */
    private static void normalizeLangfusePrompt(AiConfigEntity entity) {
        if (entity.getLangfusePromptName() == null) {
            entity.setLangfusePromptLabel(null);
        } else if (entity.getLangfusePromptLabel() == null || entity.getLangfusePromptLabel().isBlank()) {
            entity.setLangfusePromptLabel(DEFAULT_LANGFUSE_PROMPT_LABEL);
        }
    }

    private static void requireSqlPlaceholder(AiConfigEntity entity) {
        var template = entity.getSystemPromptTemplate();
        if (template != null && !template.contains(SystemPromptRenderer.SQL_PLACEHOLDER)) {
            throw new AiConfigInvalidPromptException();
        }
    }

    private void applyRagUpdate(AiConfigEntity entity, UpdateAiConfigCommand command) {
        if (command.ragEnabled() != null) {
            entity.setRagEnabled(command.ragEnabled());
        }
        if (command.ragStoreType() != null) {
            entity.setRagStoreType(command.ragStoreType());
        }
        if (command.ragTopK() != null) {
            entity.setRagTopK(command.ragTopK());
        }
        if (command.ragSimilarityThreshold() != null) {
            entity.setRagSimilarityThreshold(command.ragSimilarityThreshold());
        }
        if (command.ragEndpoint() != null) {
            entity.setRagEndpoint(blankToNull(command.ragEndpoint()));
        }
        if (command.ragCollection() != null) {
            entity.setRagCollection(blankToNull(command.ragCollection()));
        }
        entity.setRagApiKeyEncrypted(
                resolveEncryptedKey(command.ragApiKey(), entity.getRagApiKeyEncrypted()));
        if (command.embeddingProvider() != null) {
            entity.setEmbeddingProvider(command.embeddingProvider());
        }
        if (command.embeddingModel() != null) {
            entity.setEmbeddingModel(blankToNull(command.embeddingModel()));
        }
        if (command.embeddingEndpoint() != null) {
            entity.setEmbeddingEndpoint(blankToNull(command.embeddingEndpoint()));
        }
        if (command.embeddingDimensions() != null) {
            entity.setEmbeddingDimensions(clearingSentinel(command.embeddingDimensions()));
        }
        entity.setEmbeddingApiKeyEncrypted(
                resolveEncryptedKey(command.embeddingApiKey(), entity.getEmbeddingApiKeyEncrypted()));
    }

    /** Mirrors {@link UpdateAiConfigCommand} masking semantics for an encrypted key field. */
    private String resolveEncryptedKey(String submitted, String current) {
        if (submitted == null || UpdateAiConfigCommand.MASKED_API_KEY.equals(submitted)) {
            return current;
        }
        if (submitted.isBlank()) {
            return null;
        }
        return encryptionService.encrypt(submitted);
    }

    private void validateRag(AiConfigEntity e) {
        if (!e.isRagEnabled()) {
            return;
        }
        if (e.getRagStoreType() == null) {
            throw new AiConfigRagInvalidException("error.ai_config.rag.store_type_required");
        }
        if (e.getEmbeddingProvider() == null) {
            throw new AiConfigRagInvalidException("error.ai_config.rag.embedding_provider_required");
        }
        if (!AiProviderCapabilities.supportsEmbedding(e.getEmbeddingProvider())) {
            throw new AiConfigRagInvalidException("error.ai_config.rag.embedding_provider_invalid");
        }
        if (e.getEmbeddingModel() == null || e.getEmbeddingModel().isBlank()) {
            throw new AiConfigRagInvalidException("error.ai_config.rag.embedding_model_required");
        }
        if (e.getRagStoreType() == RagStoreType.QDRANT) {
            if (e.getRagEndpoint() == null || e.getRagEndpoint().isBlank()) {
                throw new AiConfigRagInvalidException("error.ai_config.rag.external_endpoint_required");
            }
            if (e.getRagCollection() == null || e.getRagCollection().isBlank()) {
                throw new AiConfigRagInvalidException("error.ai_config.rag.external_collection_required");
            }
        }
        if (e.getRagTopK() < 1 || e.getRagTopK() > 20) {
            throw new AiConfigRagInvalidException("error.ai_config.rag.top_k_range");
        }
        if (e.getRagSimilarityThreshold() < 0 || e.getRagSimilarityThreshold() > 1) {
            throw new AiConfigRagInvalidException("error.ai_config.rag.threshold_range");
        }
        validateEmbeddingDimensions(e);
    }

    /**
     * Refuses a vector length that cannot work, at configuration time rather than as an insert
     * failure halfway through the first ingest.
     *
     * <p>Two ways it cannot work. The provider may not offer it — Voyage produces 256 / 512 / 1024 /
     * 2048 and nothing else. Or the in-app store may not accept it: {@code vector(N)} is frozen by
     * Flyway V69 at the first migrate from {@code ACCESSFLOW_RAG_PGVECTOR_DIMENSIONS}, so on a
     * default deployment (1536) no Voyage model fits at all. Both messages name the two numbers and
     * the way out, because "dimension mismatch" on its own is not actionable.
     */
    private void validateEmbeddingDimensions(AiConfigEntity e) {
        var provider = e.getEmbeddingProvider();
        var requested = e.getEmbeddingDimensions();
        if (requested != null) {
            if (requested < 1) {
                throw new AiConfigRagInvalidException(
                        "error.ai_config.rag.embedding_dimensions_positive");
            }
            if (!AiProviderCapabilities.supportsConfigurableDimensions(provider)) {
                // Accepting it would be worse than refusing it: an Ollama row set to 1536 would pass
                // the pgvector check below and still emit its model's native width at ingest.
                throw new AiConfigRagInvalidException(
                        "error.ai_config.rag.embedding_dimensions_not_configurable");
            }
            var supported = AiProviderCapabilities.supportedDimensions(provider);
            if (!supported.isEmpty() && !supported.contains(requested)) {
                throw new AiConfigRagInvalidException(
                        "error.ai_config.rag.embedding_dimensions_unsupported", requested,
                        label(supported));
            }
        }
        if (e.getRagStoreType() != RagStoreType.PGVECTOR) {
            return;
        }
        var effective = effectiveDimensions(e);
        if (effective != null && effective.intValue() != ragProperties.pgvectorDimensions()) {
            throw new AiConfigRagInvalidException(
                    "error.ai_config.rag.embedding_dimensions_pgvector_mismatch", effective,
                    ragProperties.pgvectorDimensions());
        }
    }

    /**
     * The vector length this configuration will actually produce, or null when only the provider
     * knows (it varies by model, so there is nothing to check against the column). A provider with a
     * pinned default — Voyage's 1024 — is checked even when the field is left blank, because blank
     * does not mean "whatever the column happens to be".
     */
    private static Integer effectiveDimensions(AiConfigEntity e) {
        return e.getEmbeddingDimensions() != null
                ? e.getEmbeddingDimensions()
                : AiProviderCapabilities.defaultDimensions(e.getEmbeddingProvider());
    }

    /**
     * Maps the {@code 0} wire sentinel onto "no override" — the form has no way to send an absent
     * number, and {@code null} already means "leave the stored value alone" on update. Applied on
     * create too, so 0 never persists as a literal width that only fails later, when RAG is enabled.
     */
    private static Integer clearingSentinel(Integer dimensions) {
        return (dimensions != null && dimensions == 0) ? null : dimensions;
    }

    /** Supported widths, ascending, for a message the admin has to act on. */
    private static String label(Set<Integer> dimensions) {
        return dimensions.stream().sorted().map(String::valueOf).collect(Collectors.joining(", "));
    }

    /**
     * The RAG / embedding fields that affect the cached analyzer delegate. An update that changes any
     * of them must evict the delegate so the next call rebuilds the retriever / vector store.
     */
    private record RagFingerprint(
            boolean ragEnabled, RagStoreType ragStoreType, int ragTopK, double ragSimilarityThreshold,
            String ragEndpoint, String ragCollection, String ragApiKeyEncrypted,
            AiProviderType embeddingProvider, String embeddingModel, String embeddingEndpoint,
            String embeddingApiKeyEncrypted, Integer embeddingDimensions) {

        static RagFingerprint of(AiConfigEntity e) {
            return new RagFingerprint(e.isRagEnabled(), e.getRagStoreType(), e.getRagTopK(),
                    e.getRagSimilarityThreshold(), e.getRagEndpoint(), e.getRagCollection(),
                    e.getRagApiKeyEncrypted(), e.getEmbeddingProvider(), e.getEmbeddingModel(),
                    e.getEmbeddingEndpoint(), e.getEmbeddingApiKeyEncrypted(),
                    e.getEmbeddingDimensions());
        }
    }

    /**
     * Where each stored key is sent. A stored key goes to the host it was saved for and to no
     * other: an update that changes the scheme, host or port a key is sent to has to carry the
     * key again, or someone who can edit the config could collect a key they never saw.
     */
    private record KeyTargets(String chat, String rag, String embedding) {

        static KeyTargets of(AiConfigEntity e) {
            return new KeyTargets(keyTarget(e.getProvider(), e.getEndpoint()),
                    keyTarget(null, e.getRagEndpoint()),
                    keyTarget(e.getEmbeddingProvider(), e.getEmbeddingEndpoint()));
        }
    }

    private static void requireKeysForChangedTargets(KeyTargets before, AiConfigEntity entity,
                                                     UpdateAiConfigCommand command) {
        var after = KeyTargets.of(entity);
        requireKeyForChangedTarget("api_key", before.chat(), after.chat(),
                entity.getApiKeyEncrypted(), command.apiKey());
        requireKeyForChangedTarget("rag_api_key", before.rag(), after.rag(),
                entity.getRagApiKeyEncrypted(), command.ragApiKey());
        requireKeyForChangedTarget("embedding_api_key", before.embedding(), after.embedding(),
                entity.getEmbeddingApiKeyEncrypted(), command.embeddingApiKey());
    }

    private void requireKeysForMovedMembers(UUID configId, List<AiConfigModelCommand> models) {
        if (models == null) {
            return;
        }
        var existingById = new java.util.HashMap<UUID, AiConfigModelEntity>();
        for (var e : modelRepository.findByAiConfigIdOrderBySortOrderAsc(configId)) {
            existingById.put(e.getId(), e);
        }
        for (int i = 0; i < models.size(); i++) {
            var m = models.get(i);
            var row = m.id() == null ? null : existingById.get(m.id());
            if (row != null) {
                requireKeyForChangedTarget("models[" + i + "].api_key",
                        keyTarget(row.getProvider(), row.getEndpoint()),
                        keyTarget(m.provider(), blankToNull(m.endpoint())),
                        resolveKeptKey(m.apiKey(), row.getApiKeyEncrypted()), m.apiKey());
            }
        }
    }

    /** The stored ciphertext when the update keeps it, {@code null} when it clears or replaces it. */
    private static String resolveKeptKey(String submitted, String stored) {
        return isResupplied(submitted) || (submitted != null && submitted.isBlank()) ? null : stored;
    }

    private static void requireKeyForChangedTarget(String field, String before, String after,
                                                   String keptCiphertext, String submitted) {
        if (keptCiphertext != null && !isResupplied(submitted) && !before.equals(after)) {
            throw new AiConfigSecretRequiredException(field);
        }
    }

    private static boolean isResupplied(String submitted) {
        return submitted != null && !submitted.isBlank()
                && !UpdateAiConfigCommand.MASKED_API_KEY.equals(submitted);
    }

    /**
     * Scheme, host and effective port of an explicit endpoint; without one, the provider's own
     * default host. An endpoint that does not parse is compared as written, so only an identical
     * value counts as the same target.
     */
    private static String keyTarget(AiProviderType provider, String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            return "default:" + provider;
        }
        var raw = endpoint.strip();
        try {
            var uri = new java.net.URI(raw);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return raw;
            }
            var scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            int port = uri.getPort() >= 0 ? uri.getPort() : "https".equals(scheme) ? 443 : 80;
            return scheme + "://" + uri.getHost().toLowerCase(java.util.Locale.ROOT) + ":" + port;
        } catch (java.net.URISyntaxException ex) {
            return raw;
        }
    }

    private boolean hasConnectivityChange(UpdateAiConfigCommand command) {
        return command.endpoint() != null
                || command.timeoutMs() != null
                || command.maxCompletionTokens() != null;
    }

    private void applyApiKey(AiConfigEntity entity, String submitted) {
        if (submitted == null || UpdateAiConfigCommand.MASKED_API_KEY.equals(submitted)) {
            return;
        }
        if (submitted.isBlank()) {
            entity.setApiKeyEncrypted(null);
            return;
        }
        entity.setApiKeyEncrypted(encryptionService.encrypt(submitted));
    }

    private AiConfigEntity loadInOrganization(UUID id, UUID organizationId) {
        return repository.findByIdAndOrganizationId(id, organizationId)
                .orElseThrow(() -> new AiConfigNotFoundException(id));
    }

    /** Uses within the configuration's own organization: no other datasource counts. */
    private int inUseCount(AiConfigEntity entity) {
        return datasourceLookupService
                .countsByAiConfigIds(Set.of(entity.getId()), entity.getOrganizationId())
                .getOrDefault(entity.getId(), 0);
    }

    private AiConfigView toView(AiConfigEntity entity, int inUseCount,
            List<AiConfigModelView> models, List<String> guardrailPatterns) {
        return new AiConfigView(
                entity.getId(),
                entity.getOrganizationId(),
                entity.getName(),
                entity.getProvider(),
                entity.getModel(),
                entity.getEndpoint(),
                entity.getApiKeyEncrypted() != null && !entity.getApiKeyEncrypted().isBlank(),
                entity.getTimeoutMs(),
                entity.getMaxPromptTokens(),
                entity.getMaxCompletionTokens(),
                entity.getSystemPromptTemplate(),
                entity.getLangfusePromptName(),
                entity.getLangfusePromptLabel(),
                entity.isRagEnabled(),
                entity.getRagStoreType(),
                entity.getRagTopK(),
                entity.getRagSimilarityThreshold(),
                entity.getRagEndpoint(),
                entity.getRagCollection(),
                entity.getRagApiKeyEncrypted() != null && !entity.getRagApiKeyEncrypted().isBlank(),
                entity.getEmbeddingProvider(),
                entity.getEmbeddingModel(),
                entity.getEmbeddingEndpoint(),
                entity.getEmbeddingApiKeyEncrypted() != null && !entity.getEmbeddingApiKeyEncrypted().isBlank(),
                entity.getEmbeddingDimensions(),
                entity.isOrchestrationEnabled(),
                entity.getVotingStrategy(),
                entity.getVotingWeight(),
                guardrailPatterns,
                models,
                entity.getFallbackPriority(),
                inUseCount,
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    /** Maps the {@code -1}-clears update sentinel (any negative value) onto the stored NULL. */
    private static Integer normalizeFallbackPriority(Integer submitted) {
        return submitted == null || submitted < 0 ? null : submitted;
    }

    // --- Multi-model orchestration + guardrails (AF-450) ---

    private void applyOrchestration(AiConfigEntity entity, Boolean orchestrationEnabled,
            VotingStrategy votingStrategy, Double votingWeight, List<String> guardrailPatterns) {
        entity.setOrchestrationEnabled(Boolean.TRUE.equals(orchestrationEnabled));
        if (votingStrategy != null) {
            entity.setVotingStrategy(votingStrategy);
        }
        if (votingWeight != null) {
            requirePositiveWeight(votingWeight);
            entity.setVotingWeight(votingWeight);
        }
        entity.setGuardrailPatterns(serializeGuardrails(guardrailPatterns));
    }

    private void applyOrchestrationUpdate(AiConfigEntity entity, UpdateAiConfigCommand command) {
        if (command.orchestrationEnabled() != null) {
            entity.setOrchestrationEnabled(command.orchestrationEnabled());
        }
        if (command.votingStrategy() != null) {
            entity.setVotingStrategy(command.votingStrategy());
        }
        if (command.votingWeight() != null) {
            requirePositiveWeight(command.votingWeight());
            entity.setVotingWeight(command.votingWeight());
        }
        if (command.guardrailPatterns() != null) {
            entity.setGuardrailPatterns(serializeGuardrails(command.guardrailPatterns()));
        }
    }

    /**
     * Replaces the {@code ai_config_model} members for a config (AF-450). Members carrying a known id
     * are updated in place (preserving a masked API key); members without a matching id are inserted;
     * existing members absent from {@code models} are deleted. A {@code null} list leaves members
     * untouched (the update did not address orchestration members).
     */
    private void replaceModels(UUID configId, List<AiConfigModelCommand> models) {
        if (models == null) {
            return;
        }
        var existing = modelRepository.findByAiConfigIdOrderBySortOrderAsc(configId);
        var existingById = new java.util.HashMap<UUID, AiConfigModelEntity>();
        for (var e : existing) {
            existingById.put(e.getId(), e);
        }
        var keptIds = new HashSet<UUID>();
        int order = 0;
        for (var m : models) {
            validateMember(m);
            AiConfigModelEntity row;
            if (m.id() != null && existingById.containsKey(m.id())) {
                row = existingById.get(m.id());
                keptIds.add(row.getId());
            } else {
                row = new AiConfigModelEntity();
                row.setId(UUID.randomUUID());
                row.setAiConfigId(configId);
                row.setCreatedAt(Instant.now());
            }
            row.setProvider(m.provider());
            row.setModel(m.model().trim());
            row.setEndpoint(blankToNull(m.endpoint()));
            row.setApiKeyEncrypted(resolveEncryptedKey(m.apiKey(), row.getApiKeyEncrypted()));
            row.setWeight(m.weight() == null ? 1.0 : m.weight());
            row.setEnabled(m.enabled() == null || m.enabled());
            row.setSortOrder(order++);
            modelRepository.save(row);
        }
        for (var e : existing) {
            if (!keptIds.contains(e.getId())) {
                modelRepository.delete(e);
            }
        }
    }

    private static void validateMember(AiConfigModelCommand m) {
        if (m.provider() == null) {
            throw new AiConfigOrchestrationInvalidException(
                    "error.ai_config.orchestration_member_provider_required");
        }
        if (m.model() == null || m.model().isBlank()) {
            throw new AiConfigOrchestrationInvalidException(
                    "error.ai_config.orchestration_member_model_required");
        }
        if (m.weight() != null && m.weight() <= 0) {
            throw new AiConfigOrchestrationInvalidException("error.ai_config.voting_weight_invalid");
        }
        if (!AiProviderCapabilities.supportsChat(m.provider())) {
            throw new AiConfigOrchestrationInvalidException(
                    "error.ai_config.orchestration_member_provider_not_chat_capable");
        }
        if (AiProviderCapabilities.requiresEndpoint(m.provider())
                && (m.endpoint() == null || m.endpoint().isBlank())) {
            throw new AiConfigOrchestrationInvalidException(
                    "error.ai_config.orchestration_member_endpoint_required");
        }
    }

    private static void requirePositiveWeight(double weight) {
        if (weight <= 0) {
            throw new AiConfigOrchestrationInvalidException("error.ai_config.voting_weight_invalid");
        }
    }

    private String serializeGuardrails(List<String> patterns) {
        if (patterns == null || patterns.isEmpty()) {
            return "[]";
        }
        var cleaned = new ArrayList<String>(patterns.size());
        for (var p : patterns) {
            if (p == null || p.isBlank()) {
                continue;
            }
            var trimmed = p.trim();
            try {
                Pattern.compile(trimmed);
            } catch (PatternSyntaxException e) {
                throw new AiConfigOrchestrationInvalidException(
                        "error.ai_config.guardrail_pattern_invalid");
            }
            cleaned.add(trimmed);
        }
        return objectMapper.writeValueAsString(cleaned);
    }

    private List<String> parseGuardrails(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, PATTERN_LIST);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<AiConfigModelView> loadModelViews(UUID configId) {
        return modelRepository.findByAiConfigIdOrderBySortOrderAsc(configId).stream()
                .map(m -> new AiConfigModelView(m.getId(), m.getProvider(), m.getModel(),
                        m.getEndpoint(),
                        m.getApiKeyEncrypted() != null && !m.getApiKeyEncrypted().isBlank(),
                        m.getWeight(), m.isEnabled()))
                .toList();
    }

    private record OrchestrationFingerprint(boolean enabled, VotingStrategy strategy, double weight,
            String guardrailPatterns) {

        static OrchestrationFingerprint of(AiConfigEntity e) {
            return new OrchestrationFingerprint(e.isOrchestrationEnabled(), e.getVotingStrategy(),
                    e.getVotingWeight(), e.getGuardrailPatterns());
        }
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        return value.isBlank() ? null : value;
    }
}
