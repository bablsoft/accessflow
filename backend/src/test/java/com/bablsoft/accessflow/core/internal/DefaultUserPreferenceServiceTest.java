package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.LanguageNotInAllowedListException;
import com.bablsoft.accessflow.core.api.LocalizationConfigService;
import com.bablsoft.accessflow.core.api.LocalizationConfigView;
import com.bablsoft.accessflow.core.api.UnsupportedLanguageException;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException;
import com.bablsoft.accessflow.core.api.UserPreferenceInvalidException.Reason;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserPreferenceEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserPreferenceRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultUserPreferenceServiceTest {

    @Mock UserRepository userRepository;
    @Mock LocalizationConfigService localizationConfigService;
    @Mock UserPreferenceRepository userPreferenceRepository;

    private static final Instant BEFORE = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00.123456789Z");
    private static final Instant STORED_NOW = Instant.parse("2026-12-29T12:00:00.123456Z");

    private DefaultUserPreferenceService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID orgId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // The application's mapper: it leaves nulls out, which a stored value must survive.
        var objectMapper = JsonMapper.builder()
                .changeDefaultPropertyInclusion(inclusion -> inclusion
                        .withValueInclusion(JsonInclude.Include.NON_NULL)
                        .withContentInclusion(JsonInclude.Include.NON_NULL))
                .build();
        service = new DefaultUserPreferenceService(userRepository, localizationConfigService,
                userPreferenceRepository, objectMapper, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void findReturnsValueWhenSet() {
        var entity = userEntity("es");
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThat(service.findPreferredLanguage(userId)).hasValue("es");
    }

    @Test
    void findReturnsEmptyWhenNullOrBlank() {
        var entity = userEntity(null);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThat(service.findPreferredLanguage(userId)).isEmpty();

        var blank = userEntity("  ");
        when(userRepository.findById(userId)).thenReturn(Optional.of(blank));
        assertThat(service.findPreferredLanguage(userId)).isEmpty();
    }

    @Test
    void findReturnsEmptyWhenUserMissing() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        assertThat(service.findPreferredLanguage(userId)).isEmpty();
    }

    @Test
    void setRejectsUnsupportedLanguage() {
        assertThatThrownBy(() -> service.setPreferredLanguage(userId, orgId, "xx"))
                .isInstanceOf(UnsupportedLanguageException.class);
    }

    @Test
    void setRejectsLanguageNotInAllowList() {
        when(localizationConfigService.getOrDefault(orgId)).thenReturn(
                new LocalizationConfigView(orgId, List.of("en"), "en", "en"));

        assertThatThrownBy(() -> service.setPreferredLanguage(userId, orgId, "es"))
                .isInstanceOf(LanguageNotInAllowedListException.class);
    }

    @Test
    void setRejectsWhenUserMissing() {
        when(localizationConfigService.getOrDefault(orgId)).thenReturn(
                new LocalizationConfigView(orgId, List.of("en", "es"), "en", "en"));
        when(userRepository.findById(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.setPreferredLanguage(userId, orgId, "es"))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void setRejectsWhenUserBelongsToDifferentOrg() {
        var otherOrg = UUID.randomUUID();
        when(localizationConfigService.getOrDefault(otherOrg)).thenReturn(
                new LocalizationConfigView(otherOrg, List.of("en", "es"), "en", "en"));
        var entity = userEntity(null);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.setPreferredLanguage(userId, otherOrg, "es"))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void setPersistsAllowedLanguage() {
        when(localizationConfigService.getOrDefault(orgId)).thenReturn(
                new LocalizationConfigView(orgId, List.of("en", "ES"), "en", "en"));
        var entity = userEntity(null);
        when(userRepository.findById(userId)).thenReturn(Optional.of(entity));

        service.setPreferredLanguage(userId, orgId, "es");

        assertThat(entity.getPreferredLanguage()).isEqualTo("es");
    }

    @Test
    void preferencesAreEmptyForAUserWhoNeverWrote() {
        when(userPreferenceRepository.findById(userId)).thenReturn(Optional.empty());

        var view = service.getPreferences(userId);

        assertThat(view.preferences()).isEmpty();
        assertThat(view.updatedAt()).isNull();
    }

    @Test
    void preferencesAreReadAsPlainValuesWithTheirNulls() {
        when(userPreferenceRepository.findById(userId)).thenReturn(Optional.of(preferences("""
                {"ui.theme":"dark","dashboard.layout":{"size":null,"order":["a",1,1.5,true]}}""")));

        var view = service.getPreferences(userId);

        var layout = new HashMap<String, Object>();
        layout.put("size", null);
        layout.put("order", List.of("a", 1, 1.5, true));
        assertThat(view.preferences()).isEqualTo(Map.of("ui.theme", "dark", "dashboard.layout", layout));
        assertThat(view.updatedAt()).isEqualTo(BEFORE);
    }

    @Test
    void replaceDiscardsWhatWasStoredAndLeavesOutNullEntries() {
        var entity = locked("{\"nav.sidebar\":true}");

        var view = service.replacePreferences(userId, mapOf("ui.theme", "dark", "ui.density", null));

        assertThat(entity.getDocument()).isEqualTo("{\"ui.theme\":\"dark\"}");
        assertThat(entity.getUpdatedAt()).isEqualTo(STORED_NOW);
        assertThat(view.preferences()).isEqualTo(Map.of("ui.theme", "dark"));
        assertThat(view.updatedAt()).isEqualTo(STORED_NOW);
    }

    @Test
    void replaceWithAnEmptyMapResets() {
        var entity = locked("{\"nav.sidebar\":true}");

        assertThat(service.replacePreferences(userId, Map.of()).preferences()).isEmpty();
        assertThat(entity.getDocument()).isEqualTo("{}");
    }

    @Test
    void replaceRefusesABadEntryOrDocumentBeforeTouchingTheRow() {
        assertRefused(() -> service.replacePreferences(userId, Map.of("ui.language", "de")), Reason.KEY_INVALID);
        assertRefused(() -> service.replacePreferences(userId, keys(65)), Reason.DOCUMENT_TOO_LARGE);
        verifyNoInteractions(userPreferenceRepository);
    }

    @Test
    void patchSetsReplacesAndRemovesOnlyTheNamedKeys() {
        var entity = locked("""
                {"ui.theme":"light","nav.sidebar":true,"dashboard.layout":{"a":1,"b":null},"lists.page":{"x":1}}""");

        var view = service.patchPreferences(userId,
                mapOf("ui.theme", "dark", "nav.sidebar", null, "lists.page", Map.of("y", 2)));

        assertThat(entity.getDocument()).isEqualTo("""
                {"ui.theme":"dark","dashboard.layout":{"a":1,"b":null},"lists.page":{"y":2}}""");
        assertThat(entity.getUpdatedAt()).isEqualTo(STORED_NOW);
        assertThat(view.preferences()).containsOnlyKeys("ui.theme", "dashboard.layout", "lists.page");
    }

    @Test
    void numbersAreStoredWithoutAnExponent() {
        var entity = locked("{}");

        service.patchPreferences(userId, mapOf("ui.x", List.of(1e21, 1.5, 1.0, 1e-7, 7)));

        assertThat(entity.getDocument()).isEqualTo("{\"ui.x\":[1000000000000000000000,1.5,1.0,0.00000010,7]}");
    }

    @Test
    void everyWriteMakesSureThereIsARowAndThenLocksIt() {
        locked("{}");

        service.patchPreferences(userId, Map.of("ui.theme", "dark"));

        var order = inOrder(userPreferenceRepository);
        order.verify(userPreferenceRepository).insertIfAbsent(userId);
        order.verify(userPreferenceRepository).findByUserIdForUpdate(userId);
    }

    @Test
    void patchRefusesABadEntryBeforeTouchingTheRow() {
        assertRefused(() -> service.patchPreferences(userId, Map.of("other.key", 1)), Reason.NAMESPACE_UNKNOWN);
        verifyNoInteractions(userPreferenceRepository);
    }

    @Test
    void patchThatWouldOverflowTheDocumentChangesNothing() {
        var full = JsonMapper.builder().build().writeValueAsString(keys(64));
        var entity = locked(full);

        assertRefused(() -> service.patchPreferences(userId, Map.of("ui.theme", "dark")), Reason.DOCUMENT_TOO_LARGE);

        assertThat(entity.getDocument()).isEqualTo(full);
        assertThat(entity.getUpdatedAt()).isEqualTo(BEFORE);
    }

    @Test
    void patchMayReplaceAKeyOfAFullDocumentOrSwapOne() {
        locked(JsonMapper.builder().build().writeValueAsString(keys(64)));

        assertThat(service.patchPreferences(userId, Map.of("ui.k0", "new")).preferences())
                .hasSize(64).containsEntry("ui.k0", "new");
        assertThat(service.patchPreferences(userId, mapOf("ui.theme", "dark", "ui.k0", null)).preferences())
                .hasSize(64).containsKey("ui.theme").doesNotContainKey("ui.k0");
    }

    @Test
    void patchThatOnlyRemovesKeysSucceedsWhateverTheDocumentAndTheKeys() {
        locked(JsonMapper.builder().build().writeValueAsString(keys(70)));

        var view = service.patchPreferences(userId, mapOf("ui.k0", null, "Not A Key", null));

        assertThat(view.preferences()).hasSize(69).doesNotContainKey("ui.k0");
    }

    @Test
    void patchDoesNotJudgeAStoredKeyOfANamespaceItDoesNotKnow() {
        locked("{\"future.key\":1}");

        assertThat(service.patchPreferences(userId, Map.of("ui.theme", "dark")).preferences())
                .isEqualTo(Map.of("future.key", 1, "ui.theme", "dark"));
    }

    @Test
    void writingForAMissingUserIsRefused() {
        when(userPreferenceRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.replacePreferences(userId, Map.of()))
                .isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> service.patchPreferences(userId, Map.of("ui.theme", "dark")))
                .isInstanceOf(UserNotFoundException.class);
    }

    private static void assertRefused(ThrowingCallable call, Reason reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(UserPreferenceInvalidException.class,
                ex -> assertThat(ex.reason()).isEqualTo(reason));
    }

    private static Map<String, Object> keys(int count) {
        var keys = new HashMap<String, Object>();
        for (int i = 0; i < count; i++) {
            keys.put("ui.k" + i, i);
        }
        return keys;
    }

    private static Map<String, Object> mapOf(Object... keysAndValues) {
        var map = new HashMap<String, Object>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

    private UserPreferenceEntity locked(String document) {
        var entity = preferences(document);
        when(userPreferenceRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(entity));
        return entity;
    }

    private UserPreferenceEntity preferences(String document) {
        var entity = new UserPreferenceEntity();
        entity.setUserId(userId);
        entity.setDocument(document);
        entity.setUpdatedAt(BEFORE);
        return entity;
    }

    private UserEntity userEntity(String preferredLanguage) {
        var entity = new UserEntity();
        entity.setId(userId);
        var org = new OrganizationEntity();
        org.setId(orgId);
        entity.setOrganization(org);
        entity.setPreferredLanguage(preferredLanguage);
        return entity;
    }
}
