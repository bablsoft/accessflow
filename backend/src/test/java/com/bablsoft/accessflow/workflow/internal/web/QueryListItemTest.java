package com.bablsoft.accessflow.workflow.internal.web;

import com.bablsoft.accessflow.core.api.QueryListItemView;
import com.bablsoft.accessflow.core.api.QueryStatus;
import com.bablsoft.accessflow.core.api.QueryType;
import com.bablsoft.accessflow.core.api.RiskLevel;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QueryListItemTest {

    @Test
    void fromBuildsNestedRefsAndCopiesAllFields() {
        var queryId = UUID.randomUUID();
        var dsId = UUID.randomUUID();
        var userId = UUID.randomUUID();
        var scheduledFor = Instant.parse("2026-05-02T09:30:00Z");
        var view = new QueryListItemView(queryId, dsId, "Prod PG",
                userId, "alice@example.com", "Alice",
                QueryType.SELECT, QueryStatus.PENDING_REVIEW,
                RiskLevel.HIGH, 80, false,
                scheduledFor,
                Instant.parse("2026-05-01T10:00:00Z"));

        var item = QueryListItem.from(view);

        assertThat(item.id()).isEqualTo(queryId);
        assertThat(item.datasource()).isEqualTo(new QueryListItem.DatasourceRef(dsId, "Prod PG"));
        assertThat(item.submittedBy())
                .isEqualTo(new QueryListItem.SubmitterRef(userId, "alice@example.com", "Alice"));
        assertThat(item.queryType()).isEqualTo(QueryType.SELECT);
        assertThat(item.status()).isEqualTo(QueryStatus.PENDING_REVIEW);
        assertThat(item.riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(item.riskScore()).isEqualTo(80);
        assertThat(item.aiFailed()).isFalse();
        assertThat(item.scheduledFor()).isEqualTo(scheduledFor);
        assertThat(item.recurring()).isFalse();
        assertThat(item.recurringParentId()).isNull();
        assertThat(item.createdAt()).isEqualTo(Instant.parse("2026-05-01T10:00:00Z"));
    }

    @Test
    void fromCarriesTheCallingApplication() {
        var view = new QueryListItemView(UUID.randomUUID(), UUID.randomUUID(), "ds",
                UUID.randomUUID(), "a@b.com", "A",
                QueryType.SELECT, QueryStatus.EXECUTED, null, null, false,
                null, false, null, Instant.now(), "reporting",
                com.bablsoft.accessflow.core.api.ApplicationNameSource.API_KEY);

        var item = QueryListItem.from(view);

        assertThat(item.applicationName()).isEqualTo("reporting");
        assertThat(item.applicationNameSource())
                .isEqualTo(com.bablsoft.accessflow.core.api.ApplicationNameSource.API_KEY);
    }

    @Test
    void fromCarriesRecurringSeriesMarkers() {
        var parentId = UUID.randomUUID();
        var view = new QueryListItemView(UUID.randomUUID(), UUID.randomUUID(), "ds",
                UUID.randomUUID(), "a@b.com", "A",
                QueryType.SELECT, QueryStatus.EXECUTED, null, null, false,
                null, true, parentId,
                Instant.now());

        var item = QueryListItem.from(view);

        assertThat(item.recurring()).isTrue();
        assertThat(item.recurringParentId()).isEqualTo(parentId);
    }

    @Test
    void fromHandlesNullRiskFields() {
        var view = new QueryListItemView(UUID.randomUUID(), UUID.randomUUID(), "ds",
                UUID.randomUUID(), "a@b.com", "A",
                QueryType.SELECT, QueryStatus.PENDING_AI, null, null, false,
                null,
                Instant.now());

        var item = QueryListItem.from(view);

        assertThat(item.riskLevel()).isNull();
        assertThat(item.riskScore()).isNull();
        assertThat(item.aiFailed()).isFalse();
        assertThat(item.scheduledFor()).isNull();
    }

    @Test
    void fromCarriesAiFailedFlag() {
        var view = new QueryListItemView(UUID.randomUUID(), UUID.randomUUID(), "ds",
                UUID.randomUUID(), "a@b.com", "A",
                QueryType.SELECT, QueryStatus.PENDING_REVIEW,
                RiskLevel.CRITICAL, 100, true,
                null,
                Instant.now());

        var item = QueryListItem.from(view);

        assertThat(item.aiFailed()).isTrue();
        assertThat(item.scheduledFor()).isNull();
    }

    @Test
    void fromCarriesTheResubmissionLink() {
        var original = UUID.randomUUID();
        var view = new QueryListItemView(UUID.randomUUID(), UUID.randomUUID(), "ds",
                UUID.randomUUID(), "a@b.com", "A", QueryType.SELECT, QueryStatus.PENDING_AI, null, null,
                false, null, false, null, Instant.now(), null, null, original);

        assertThat(QueryListItem.from(view).resubmissionOfId()).isEqualTo(original);
    }
}
