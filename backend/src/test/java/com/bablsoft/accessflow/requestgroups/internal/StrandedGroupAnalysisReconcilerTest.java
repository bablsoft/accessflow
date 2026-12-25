package com.bablsoft.accessflow.requestgroups.internal;

import com.bablsoft.accessflow.requestgroups.api.RequestGroupStatus;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupItemRepository;
import com.bablsoft.accessflow.requestgroups.internal.persistence.repo.RequestGroupRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrandedGroupAnalysisReconcilerTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");

    @Mock private RequestGroupRepository groupRepository;
    @Mock private RequestGroupItemRepository itemRepository;
    @Mock private GroupAnalysisRouter router;
    @Mock private PlatformTransactionManager transactionManager;

    private final RequestGroupItemEntity first = new RequestGroupItemEntity();
    private final RequestGroupItemEntity second = new RequestGroupItemEntity();
    private StrandedGroupAnalysisReconciler reconciler;
    private RequestGroupEntity group;

    @BeforeEach
    void setUp() {
        reconciler = new StrandedGroupAnalysisReconciler(groupRepository, itemRepository, router,
                Clock.fixed(NOW, ZoneOffset.UTC));
        group = new RequestGroupEntity();
        group.setId(UUID.randomUUID());
        group.setStatus(RequestGroupStatus.PENDING_AI);
        lenient().when(router.outsideTransaction()).thenReturn(new TransactionTemplate(transactionManager));
    }

    @Test
    void anUnknownGroupIsLeftAlone() {
        when(groupRepository.findByIdForUpdate(group.getId())).thenReturn(Optional.empty());

        assertThat(reconciler.reconcile(group.getId())).isFalse();
        verify(router, never()).route(any(), any(), anyBoolean());
    }

    @Test
    void aGroupThatMovedOnIsLeftAlone() {
        group.setStatus(RequestGroupStatus.CANCELLED);
        when(groupRepository.findByIdForUpdate(group.getId())).thenReturn(Optional.of(group));

        assertThat(reconciler.reconcile(group.getId())).isFalse();
        verify(router, never()).route(any(), any(), anyBoolean());
    }

    @ParameterizedTest
    @CsvSource({"-1,true", "1,false"})
    void anOverdueScheduledGroupNeedsAHumanEvenWithoutAi(int secondsFromNow, boolean review) {
        group.setScheduledFor(NOW.plusSeconds(secondsFromNow));
        when(groupRepository.findByIdForUpdate(group.getId())).thenReturn(Optional.of(group));
        when(itemRepository.findByGroupIdOrderBySequenceOrderAsc(group.getId())).thenReturn(List.of(first));
        when(router.isAiSwitchedOff(group, first)).thenReturn(true);

        assertThat(reconciler.reconcile(group.getId())).isTrue();
        verify(router).route(group, List.of(first), review);
    }

    /** One member that should have been analyzed is enough to need a human. */
    @ParameterizedTest
    @CsvSource({"true,true,false", "true,false,true", "false,true,true"})
    void routesAsFailedUnlessAiIsOffForEveryMember(boolean firstOff, boolean secondOff, boolean failed) {
        var items = List.of(first, second);
        when(groupRepository.findByIdForUpdate(group.getId())).thenReturn(Optional.of(group));
        when(itemRepository.findByGroupIdOrderBySequenceOrderAsc(group.getId())).thenReturn(items);
        lenient().when(router.isAiSwitchedOff(group, first)).thenReturn(firstOff);
        lenient().when(router.isAiSwitchedOff(group, second)).thenReturn(secondOff);

        assertThat(reconciler.reconcile(group.getId())).isTrue();
        verify(router).route(group, items, failed);
    }
}
