package com.bablsoft.accessflow.workflow.internal;

import com.bablsoft.accessflow.workflow.api.StatementCapability;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DatasourceAccessDeniedExceptionTest {

    @Test
    void carriesTheRefusalAndStaysAnAccessDeniedException() {
        var datasourceId = UUID.randomUUID();

        var ex = new DatasourceAccessDeniedException("detail",
                DatasourceAccessDenialReason.TABLE_NOT_ALLOWED, datasourceId,
                StatementCapability.READ, List.of("public.orders"), true);

        assertThat(ex).isInstanceOf(AccessDeniedException.class).hasMessage("detail");
        assertThat(ex.reason()).isEqualTo(DatasourceAccessDenialReason.TABLE_NOT_ALLOWED);
        assertThat(ex.datasourceId()).isEqualTo(datasourceId);
        assertThat(ex.capability()).isEqualTo(StatementCapability.READ);
        assertThat(ex.objects()).containsExactly("public.orders");
        assertThat(ex.requestable()).isTrue();
    }

    @Test
    void doesNotFollowLaterChangesToTheGivenNames() {
        var names = new ArrayList<>(List.of("public.orders"));

        var ex = new DatasourceAccessDeniedException("detail",
                DatasourceAccessDenialReason.TABLE_DENIED, UUID.randomUUID(),
                StatementCapability.WRITE, names, false);
        names.clear();

        assertThat(ex.objects()).containsExactly("public.orders");
    }
}
