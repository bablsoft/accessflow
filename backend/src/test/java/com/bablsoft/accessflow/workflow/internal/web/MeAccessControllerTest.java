package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.DatasourcePermissionSourceKind;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.workflow.api.MyAccessOverview;
import com.bablsoft.accessflow.workflow.api.MyAccessService;
import com.bablsoft.accessflow.workflow.api.MyAccessSource;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccess;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Entry;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Limit;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.Scope;
import com.bablsoft.accessflow.workflow.api.MyDatasourceAccessDetail.TableRowLimit;
import com.bablsoft.accessflow.workflow.internal.web.MyDatasourceAccessDetailResponse.EntryResponse;
import com.bablsoft.accessflow.workflow.internal.web.MyDatasourceAccessDetailResponse.LimitResponse;
import com.bablsoft.accessflow.workflow.internal.web.MyDatasourceAccessDetailResponse.ScopeResponse;
import com.bablsoft.accessflow.workflow.internal.web.MyDatasourceAccessDetailResponse.TableRowLimitResponse;
import com.bablsoft.accessflow.workflow.internal.web.MyDatasourceAccessResponse.SourceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Parameter;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MeAccessControllerTest {

    private static final Instant EXPIRY = Instant.parse("2099-01-01T00:00:00Z");

    @Mock MyAccessService myAccessService;

    private MeAccessController controller;
    private final UUID userId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID datasourceId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        controller = new MeAccessController(myAccessService);
    }

    @Test
    void overviewMapsEveryRowAndItsSources() {
        when(myAccessService.overview(organizationId, userId))
                .thenReturn(new MyAccessOverview(true, List.of(access())));

        var response = controller.overview(userId, organizationId);

        assertThat(response.queryAdmin()).isTrue();
        assertThat(response.datasources()).containsExactly(new MyDatasourceAccessResponse(
                datasourceId, "prod", DbType.POSTGRESQL, true, false, true, false, EXPIRY, true,
                sources()));
    }

    @Test
    void detailMapsEveryField() {
        when(myAccessService.datasource(organizationId, userId, datasourceId)).thenReturn(
                detail(new Limit(1024, List.of(1))));

        var response = controller.datasource(datasourceId, userId, organizationId);

        assertThat(response).isEqualTo(new MyDatasourceAccessDetailResponse(datasourceId, "prod",
                DbType.POSTGRESQL, true, false, true, false, EXPIRY, true, sources(),
                new ScopeResponse(true, List.of()),
                new ScopeResponse(false, List.of(new EntryResponse("orders", List.of(0, 1)))),
                List.of(new EntryResponse("hr", List.of(0))),
                List.of(new EntryResponse("salaries", List.of(0))),
                List.of(new EntryResponse("users.ssn", List.of(0))),
                List.of(new EntryResponse("users.phone", List.of(0))),
                List.of(new EntryResponse("CTE", List.of(1))),
                new LimitResponse(50, List.of()), new LimitResponse(1024, List.of(1)),
                List.of(new TableRowLimitResponse("public", "orders", 10)),
                List.of("users.email"), List.of("orders")));
    }

    @Test
    void detailWithoutABytesLimitLeavesItOut() {
        when(myAccessService.datasource(organizationId, userId, datasourceId))
                .thenReturn(detail(null));

        assertThat(controller.datasource(datasourceId, userId, organizationId).bytesScannedLimit())
                .isNull();
    }

    /** No request can name another user: every handler input but the datasource is the principal. */
    @Test
    void theOnlyRequestInputIsTheDatasourceId() {
        var requestInputs = Arrays.stream(MeAccessController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(GetMapping.class))
                .flatMap(m -> Arrays.stream(m.getParameters()))
                .filter(p -> !p.isAnnotationPresent(AuthenticationPrincipal.class))
                .map(Parameter::getName);

        assertThat(requestInputs).containsExactly("datasourceId");
    }

    private MyDatasourceAccess access() {
        return new MyDatasourceAccess(datasourceId, "prod", DbType.POSTGRESQL, true, false, true,
                false, EXPIRY, true, List.of(
                new MyAccessSource(DatasourcePermissionSourceKind.DIRECT, null, true, false, false,
                        false, EXPIRY, requestId),
                new MyAccessSource(DatasourcePermissionSourceKind.GROUP, "analysts", false, false,
                        true, false, null, null)));
    }

    private List<SourceResponse> sources() {
        return List.of(
                new SourceResponse(DatasourcePermissionSourceKind.DIRECT, null, true, false, false,
                        false, EXPIRY, requestId),
                new SourceResponse(DatasourcePermissionSourceKind.GROUP, "analysts", false, false,
                        true, false, null, null));
    }

    private MyDatasourceAccessDetail detail(Limit bytesScannedLimit) {
        return new MyDatasourceAccessDetail(access(), new Scope(true, List.of()),
                new Scope(false, List.of(new Entry("orders", List.of(0, 1)))),
                List.of(new Entry("hr", List.of(0))),
                List.of(new Entry("salaries", List.of(0))),
                List.of(new Entry("users.ssn", List.of(0))),
                List.of(new Entry("users.phone", List.of(0))),
                List.of(new Entry("CTE", List.of(1))),
                new Limit(50, List.of()), bytesScannedLimit,
                List.of(new TableRowLimit("public", "orders", 10)),
                List.of("users.email"), List.of("orders"));
    }
}
