package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.notifications.api.NotificationPreferenceService;
import com.bablsoft.accessflow.security.api.JwtClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own notification preferences (#1483). No endpoint takes a user id. */
@RestController
@RequestMapping("/api/v1/me/notification-preferences")
@Tag(name = "Me Notification Preferences", description = "How the caller is notified")
@RequiredArgsConstructor
class NotificationPreferenceController {

    private final NotificationPreferenceService preferenceService;

    @GetMapping
    @Operation(summary = "Read the caller's notification preferences")
    @ApiResponse(responseCode = "200", description = "All categories; the defaults when nothing is stored")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    NotificationPreferenceResponse get(Authentication authentication) {
        var caller = currentClaims(authentication);
        return NotificationPreferenceResponse.from(
                preferenceService.get(caller.organizationId(), caller.userId()));
    }

    @PutMapping
    @Operation(summary = "Replace the caller's notification preferences")
    @ApiResponse(responseCode = "200", description = "The stored preferences with their new version")
    @ApiResponse(responseCode = "400", description = "Validation error")
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    @ApiResponse(responseCode = "409", description = "Saved since the given version was read")
    @ApiResponse(responseCode = "422", description = "The preferences break a rule; see reason")
    NotificationPreferenceResponse update(@Valid @RequestBody UpdateNotificationPreferencesRequest body,
                                          Authentication authentication) {
        var caller = currentClaims(authentication);
        return NotificationPreferenceResponse.from(
                preferenceService.update(caller.organizationId(), caller.userId(), body.toCommand()));
    }

    private static JwtClaims currentClaims(Authentication authentication) {
        return (JwtClaims) authentication.getPrincipal();
    }
}
