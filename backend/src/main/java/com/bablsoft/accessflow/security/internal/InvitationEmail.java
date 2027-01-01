package com.bablsoft.accessflow.security.internal;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The constraints of {@code InviteUserRequest.email}, checked per row of a bulk invite (#1492). */
record InvitationEmail(@NotBlank @Email @Size(max = 255) String value) {
}
