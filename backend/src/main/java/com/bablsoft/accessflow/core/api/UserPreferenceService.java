package com.bablsoft.accessflow.core.api;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Per-user preferences: the UI language, and a document of UI state that follows the user across
 * browsers (#1503).
 *
 * <p>The document is a flat map from a namespaced key ({@link UserPreferenceNamespace}) to a JSON
 * value. Its values are opaque: no authorization, routing, masking or notification decision may
 * read them, and they never hold secrets, SQL or result data. The language is not part of it.
 */
public interface UserPreferenceService {

    /**
     * Returns the user's persisted {@code preferred_language} as a BCP-47 code, or
     * {@link Optional#empty()} when the column is null.
     */
    Optional<String> findPreferredLanguage(UUID userId);

    /**
     * Sets the user's preferred language. The {@code language} must be in the organization's
     * {@link LocalizationConfigService#getOrDefault(UUID) available languages}.
     *
     * @throws UserNotFoundException                 if the user does not exist
     * @throws UnsupportedLanguageException          if {@code language} is not a {@link SupportedLanguage}
     * @throws LanguageNotInAllowedListException     if {@code language} is not in the org allow-list
     */
    void setPreferredLanguage(UUID userId, UUID organizationId, String language);

    /** Returns the user's document; empty, with no {@code updatedAt}, when nothing was ever written. */
    UserPreferencesView getPreferences(UUID userId);

    /**
     * Replaces the whole document. An empty map resets the user to the defaults, and an entry whose
     * value is null is not stored.
     *
     * @throws UserPreferenceInvalidException if a key, a value or the document is refused; nothing
     *                                        is changed
     * @throws UserNotFoundException          if the user does not exist
     */
    UserPreferencesView replacePreferences(UUID userId, Map<String, Object> preferences);

    /**
     * Changes only the named keys: a value replaces the stored one as a whole, null removes the key.
     * The last write wins for each key. A change that only removes keys always succeeds.
     *
     * @throws UserPreferenceInvalidException if a key, a value or the resulting document is refused;
     *                                        nothing is changed
     * @throws UserNotFoundException          if the user does not exist
     */
    UserPreferencesView patchPreferences(UUID userId, Map<String, Object> changes);
}
