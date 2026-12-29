package com.bablsoft.accessflow.security.internal.web;

import com.bablsoft.accessflow.core.api.UserPreferenceService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import com.bablsoft.accessflow.security.internal.web.model.MePreferencesResponse;
import com.bablsoft.accessflow.security.internal.web.model.UpdateMePreferencesRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/me/preferences")
@Tag(name = "Me Preferences", description = "The caller's document of UI preferences")
@RequiredArgsConstructor
class MePreferencesController {

    private final UserPreferenceService userPreferenceService;

    @GetMapping
    @Operation(summary = "Read the caller's UI preferences")
    @ApiResponse(responseCode = "200", description = "The preferences; empty when none were ever written")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    MePreferencesResponse get(Authentication authentication) {
        return MePreferencesResponse.from(userPreferenceService.getPreferences(callerId(authentication)));
    }

    @PutMapping
    @Operation(summary = "Replace the caller's UI preferences")
    @ApiResponse(responseCode = "200", description = "The stored preferences")
    @ApiResponse(responseCode = "400", description = "Missing preferences, or a refused key, value or document")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    @ApiResponse(responseCode = "404", description = "The account no longer exists")
    MePreferencesResponse replace(@Valid @RequestBody UpdateMePreferencesRequest body,
                                  Authentication authentication) {
        return MePreferencesResponse.from(
                userPreferenceService.replacePreferences(callerId(authentication), body.preferences()));
    }

    @PatchMapping
    @Operation(summary = "Change the named UI preferences of the caller; null removes a key")
    @ApiResponse(responseCode = "200", description = "The resulting preferences")
    @ApiResponse(responseCode = "400", description = "Missing preferences, or a refused key, value or document")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    @ApiResponse(responseCode = "404", description = "The account no longer exists")
    MePreferencesResponse patch(@Valid @RequestBody UpdateMePreferencesRequest body,
                                Authentication authentication) {
        return MePreferencesResponse.from(
                userPreferenceService.patchPreferences(callerId(authentication), body.preferences()));
    }

    private static UUID callerId(Authentication authentication) {
        return ((JwtClaims) authentication.getPrincipal()).userId();
    }
}
