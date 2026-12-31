package com.bablsoft.accessflow.security.api;

import java.util.UUID;

/** A user group an invitation names and that still exists (#1491). */
public record UserInvitationGroupView(UUID id, String name) {}
