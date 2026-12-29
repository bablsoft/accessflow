package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.LanguageNotInAllowedListException;
import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.SupportedLanguage;
import com.bablsoft.accessflow.core.api.UnsupportedLanguageException;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserPreferenceService;
import com.bablsoft.accessflow.core.api.UserPreferencesView;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserPreferenceEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserPreferenceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
class DefaultUserPreferenceService implements UserPreferenceService {

    private static final TypeReference<LinkedHashMap<String, Object>> DOCUMENT = new TypeReference<>() { };

    private final UserRepository userRepository;
    private final LocalizationConfigService localizationConfigService;
    private final UserPreferenceRepository userPreferenceRepository;
    private final Clock clock;
    private final ObjectMapper documentMapper;
    private final UserPreferenceDocumentValidator documentValidator;

    DefaultUserPreferenceService(UserRepository userRepository,
                                 LocalizationConfigService localizationConfigService,
                                 UserPreferenceRepository userPreferenceRepository,
                                 ObjectMapper objectMapper,
                                 Clock clock) {
        this.userRepository = userRepository;
        this.localizationConfigService = localizationConfigService;
        this.userPreferenceRepository = userPreferenceRepository;
        this.clock = clock;
        this.documentMapper = documentMapper(objectMapper);
        this.documentValidator = new UserPreferenceDocumentValidator(documentMapper);
    }

    /**
     * The mapper a document is written and measured with. The application's own leaves nulls out of
     * maps too, which would change a stored value. Numbers are written without an exponent, as
     * {@code jsonb} keeps them: measured as {@code 1.0E308}, a value within its cap would come back
     * as 309 digits.
     */
    static ObjectMapper documentMapper(ObjectMapper objectMapper) {
        var plainNumbers = new SimpleModule().addSerializer(Double.class, new ValueSerializer<>() {
            @Override
            public void serialize(Double number, JsonGenerator generator, SerializationContext context) {
                generator.writeNumber(BigDecimal.valueOf(number).toPlainString());
            }
        });
        return objectMapper.rebuild()
                .changeDefaultPropertyInclusion(inclusion -> inclusion
                        .withValueInclusion(JsonInclude.Include.ALWAYS)
                        .withContentInclusion(JsonInclude.Include.ALWAYS))
                .addModule(plainNumbers)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> findPreferredLanguage(UUID userId) {
        return userRepository.findById(userId)
                .map(u -> u.getPreferredLanguage())
                .filter(s -> s != null && !s.isBlank());
    }

    @Override
    @Transactional
    public void setPreferredLanguage(UUID userId, UUID organizationId, String language) {
        if (SupportedLanguage.fromCode(language).isEmpty()) {
            throw new UnsupportedLanguageException(language);
        }
        var allowed = localizationConfigService.getOrDefault(organizationId).availableLanguages();
        if (allowed.stream().noneMatch(c -> c.equalsIgnoreCase(language))) {
            throw new LanguageNotInAllowedListException(language);
        }
        var entity = userRepository.findById(userId)
                .orElseThrow(() -> new UserNotFoundException(userId));
        if (!entity.getOrganization().getId().equals(organizationId)) {
            throw new UserNotFoundException(userId);
        }
        entity.setPreferredLanguage(language);
    }

    @Override
    @Transactional(readOnly = true)
    public UserPreferencesView getPreferences(UUID userId) {
        return userPreferenceRepository.findById(userId)
                .map(entity -> toView(readDocument(entity), entity))
                .orElseGet(() -> new UserPreferencesView(Map.of(), null));
    }

    @Override
    @Transactional
    public UserPreferencesView replacePreferences(UUID userId, Map<String, Object> preferences) {
        var document = new LinkedHashMap<>(preferences);
        document.values().removeIf(Objects::isNull);
        document.forEach(documentValidator::validateEntry);
        documentValidator.validateDocument(document);
        return store(document, lockDocument(userId));
    }

    @Override
    @Transactional
    public UserPreferencesView patchPreferences(UUID userId, Map<String, Object> changes) {
        boolean setsAKey = false;
        for (var change : changes.entrySet()) {
            if (change.getValue() != null) {
                documentValidator.validateEntry(change.getKey(), change.getValue());
                setsAKey = true;
            }
        }
        var entity = lockDocument(userId);
        var document = readDocument(entity);
        changes.forEach((key, value) -> {
            if (value == null) {
                document.remove(key);
            } else {
                document.put(key, value);
            }
        });
        // Only the caps, and only when something is added: stored keys are not judged again, since a
        // newer replica may have written a namespace this one does not know yet.
        if (setsAKey) {
            documentValidator.validateDocument(document);
        }
        return store(document, entity);
    }

    private UserPreferenceEntity lockDocument(UUID userId) {
        userPreferenceRepository.insertIfAbsent(userId);
        return userPreferenceRepository.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new UserNotFoundException(userId));
    }

    private Map<String, Object> readDocument(UserPreferenceEntity entity) {
        return documentMapper.readValue(entity.getDocument(), DOCUMENT);
    }

    private UserPreferencesView store(Map<String, Object> document, UserPreferenceEntity entity) {
        entity.setDocument(documentMapper.writeValueAsString(document));
        // PostgreSQL keeps microseconds: this answer and a later read must name the same instant.
        entity.setUpdatedAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
        return toView(document, entity);
    }

    private static UserPreferencesView toView(Map<String, Object> document, UserPreferenceEntity entity) {
        return new UserPreferencesView(Collections.unmodifiableMap(document), entity.getUpdatedAt());
    }
}
