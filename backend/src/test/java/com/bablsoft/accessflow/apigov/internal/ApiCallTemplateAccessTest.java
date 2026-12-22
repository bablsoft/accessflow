package com.bablsoft.accessflow.apigov.internal;

import com.bablsoft.accessflow.apigov.api.ApiCallTemplateAccessDeniedException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateNotFoundException;
import com.bablsoft.accessflow.apigov.api.ApiCallTemplateVisibility;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiCallTemplateAccessTest {

    private final UUID org = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @Test
    void theOwnerMayReadAndChangeAPrivateTemplate() {
        var t = ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.PRIVATE);

        assertThat(ApiCallTemplateAccess.requireVisible(Optional.of(t), t.getId(), org, owner)).isSameAs(t);
        assertThat(ApiCallTemplateAccess.requireOwned(Optional.of(t), t.getId(), org, owner)).isSameAs(t);
    }

    @Test
    void anotherUsersPrivateTemplateIsNotFoundForReadAndChange() {
        var t = ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.PRIVATE);

        assertThatThrownBy(() -> ApiCallTemplateAccess.requireVisible(Optional.of(t), t.getId(), org, other))
                .isInstanceOf(ApiCallTemplateNotFoundException.class);
        assertThatThrownBy(() -> ApiCallTemplateAccess.requireOwned(Optional.of(t), t.getId(), org, other))
                .isInstanceOf(ApiCallTemplateNotFoundException.class);
    }

    @Test
    void aTeamTemplateIsReadableButNotChangeableByOthers() {
        var t = ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.TEAM);

        assertThat(ApiCallTemplateAccess.requireVisible(Optional.of(t), t.getId(), org, other)).isSameAs(t);
        assertThatThrownBy(() -> ApiCallTemplateAccess.requireOwned(Optional.of(t), t.getId(), org, other))
                .isInstanceOf(ApiCallTemplateAccessDeniedException.class);
    }

    @Test
    void aForeignOrMissingTemplateIsNotFoundEvenForItsOwner() {
        var t = ApiCallTemplateFixtures.template(org, owner, ApiCallTemplateVisibility.TEAM);

        assertThatThrownBy(() -> ApiCallTemplateAccess.requireVisible(Optional.of(t), t.getId(),
                UUID.randomUUID(), owner)).isInstanceOf(ApiCallTemplateNotFoundException.class);
        assertThatThrownBy(() -> ApiCallTemplateAccess.requireVisible(Optional.empty(), t.getId(), org, owner))
                .isInstanceOf(ApiCallTemplateNotFoundException.class);
    }
}
