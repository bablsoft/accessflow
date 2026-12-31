package com.bablsoft.accessflow.security.api;

import com.bablsoft.accessflow.core.api.TextSearch;

/**
 * Optional filters of the invitation list (#1491); {@code null} means no filter. {@code status} has
 * the meaning {@link UserInvitationView#status()} reports, and {@code query} matches the email under
 * the {@link TextSearch} rule.
 */
public record UserInvitationFilter(UserInvitationStatusType status, String query) {}
