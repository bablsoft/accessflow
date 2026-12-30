package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.SaveSavedViewCommand;
import com.bablsoft.accessflow.core.api.SavedViewInvalidException;
import com.bablsoft.accessflow.core.api.SavedViewInvalidException.Reason;
import com.bablsoft.accessflow.core.api.SavedViewLimitExceededException;
import com.bablsoft.accessflow.core.api.SavedViewList;
import com.bablsoft.accessflow.core.api.SavedViewNameConflictException;
import com.bablsoft.accessflow.core.api.SavedViewNotFoundException;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.internal.persistence.entity.SavedViewEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.SavedViewRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultSavedViewServiceTest {

    private static final Instant CREATED = Instant.parse("2026-12-01T08:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00.123456789Z");
    private static final Instant NOW_MICROS = Instant.parse("2026-12-30T12:00:00.123456Z");
    private static final Map<String, Object> STATE = Map.of("v", 1);

    @Mock SavedViewRepository repository;
    @Mock UserRepository userRepository;

    private final UUID userId = UUID.randomUUID();
    private final UUID viewId = UUID.randomUUID();
    private DefaultSavedViewService service;

    @BeforeEach
    void setUp() {
        service = new DefaultSavedViewService(repository, userRepository, JsonMapper.builder().build(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        lenient().when(userRepository.existsById(userId)).thenReturn(true);
        lenient().when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void listReturnsTheViewsInTheOrderOfTheRepository() {
        var first = stored("A", true);
        first.setState("{\"sort\":null,\"hidden_columns\":[\"ip\"]}");
        when(repository.findAllOfList(userId, "audit_log")).thenReturn(List.of(first, stored("b", false)));

        var views = service.list(userId, SavedViewList.AUDIT_LOG);

        assertThat(views).extracting("name").containsExactly("A", "b");
        assertThat(views.getFirst().isDefault()).isTrue();
        assertThat(views.getFirst().state()).containsEntry("hidden_columns", List.of("ip")).containsEntry("sort", null);
    }

    @Test
    void createStoresTheStrippedNameAndTheState() {
        var state = Collections.<String, Object>singletonMap("sort", null);

        var view = service.create(userId, command("  Failed this week\u2003", state, false));

        assertThat(view.id()).isNotNull();
        assertThat(view.list()).isEqualTo(SavedViewList.QUERIES);
        assertThat(view.name()).isEqualTo("Failed this week");
        assertThat(view.state()).isEqualTo(state);
        assertThat(view.isDefault()).isFalse();
        assertThat(view.createdAt()).isEqualTo(NOW_MICROS);
        assertThat(view.updatedAt()).isEqualTo(NOW_MICROS);
        verify(repository).saveAndFlush(argThat(entity ->
                entity.getUserId().equals(userId) && entity.getListKey().equals("queries")
                        && entity.getState().equals("{\"sort\":null}")));
        verify(repository, never()).clearDefault(any(), any(), any());
    }

    @Test
    void createLocksBeforeItCounts() {
        service.create(userId, command("a", STATE, false));

        var order = inOrder(repository);
        order.verify(repository).lockWrites(anyLong());
        order.verify(repository).countByUserIdAndListKey(userId, "queries");
        order.verify(repository).saveAndFlush(any());
    }

    @Test
    void aNewDefaultClearsThePreviousOneOfTheSameListFirst() {
        var view = service.create(userId, command("a", STATE, true));

        assertThat(view.isDefault()).isTrue();
        var order = inOrder(repository);
        order.verify(repository).clearDefault(userId, "queries", view.id());
        order.verify(repository).saveAndFlush(any());
    }

    @Test
    void createRefusesTheTwentyFirstView() {
        when(repository.countByUserIdAndListKey(userId, "queries")).thenReturn(20L);

        assertThatThrownBy(() -> service.create(userId, command("a", STATE, false)))
                .isInstanceOfSatisfying(SavedViewLimitExceededException.class,
                        ex -> assertThat(ex.limit()).isEqualTo(20));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void createAcceptsTheTwentiethView() {
        when(repository.countByUserIdAndListKey(userId, "queries")).thenReturn(19L);

        assertThat(service.create(userId, command("a", STATE, false))).isNotNull();
    }

    @Test
    void createForADeletedUserIsUserNotFound() {
        when(userRepository.existsById(userId)).thenReturn(false);

        assertThatThrownBy(() -> service.create(userId, command("a", STATE, false)))
                .isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void createRefusesATakenNameAndKeepsTheDefault() {
        when(repository.isNameTaken(eq(userId), eq("queries"), eq("a"), any())).thenReturn(true);

        assertThatThrownBy(() -> service.create(userId, command("a", STATE, true)))
                .isInstanceOf(SavedViewNameConflictException.class);
        verify(repository, never()).clearDefault(any(), any(), any());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void aRacedNameViolationIsTheSameConflict() {
        when(repository.saveAndFlush(any())).thenThrow(violation("uq_saved_views_user_list_name"));

        assertThatThrownBy(() -> service.create(userId, command("a", STATE, false)))
                .isInstanceOf(SavedViewNameConflictException.class);
    }

    @Test
    void anyOtherViolationIsNotReportedAsANameConflict() {
        when(repository.saveAndFlush(any())).thenThrow(violation("uq_saved_views_user_list_default"));

        assertThatThrownBy(() -> service.create(userId, command("a", STATE, false)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aViolationWithoutAMessageIsRethrown() {
        when(repository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException(null));

        assertThatThrownBy(() -> service.create(userId, command("a", STATE, false)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " \t\u2003", "a\0b", "\uD83D"})
    void refusesABadNameOnEveryWrite(String name) {
        refuses(command(name, STATE, false), Reason.NAME_INVALID);
    }

    @Test
    void aNameHasAtMost80Characters() {
        assertThat(service.create(userId, command("a".repeat(80), STATE, false)).name()).hasSize(80);
        refuses(command("a".repeat(81), STATE, false), Reason.NAME_INVALID);
    }

    @Test
    void refusesAStateThatCannotBeStored() {
        refuses(command("a", null, false), Reason.STATE_INVALID);
        refuses(command("a", Map.of("q", "\0"), false), Reason.STATE_INVALID);
    }

    @Test
    void aStateIsNestedAtMost32Levels() {
        assertThat(service.create(userId, command("a", nested(32), false))).isNotNull();
        refuses(command("a", nested(33), false), Reason.STATE_INVALID);
    }

    @Test
    void aStateHasAtMost8KiB() {
        int envelope = "{\"q\":\"\"}".length();
        assertThat(service.create(userId, command("a", Map.of("q", "x".repeat(8192 - envelope)), false))).isNotNull();
        refuses(command("a", Map.of("q", "x".repeat(8193 - envelope)), false), Reason.STATE_TOO_LARGE);
    }

    @Test
    void updateReplacesTheContentAndKeepsTheListAndTheCreationTime() {
        owned(stored("old", true));

        var view = service.update(userId, viewId,
                new SaveSavedViewCommand(SavedViewList.AUDIT_LOG, " new ", Map.of("v", 2), false));

        assertThat(view.id()).isEqualTo(viewId);
        assertThat(view.list()).isEqualTo(SavedViewList.QUERIES);
        assertThat(view.name()).isEqualTo("new");
        assertThat(view.state()).isEqualTo(Map.of("v", 2));
        assertThat(view.isDefault()).isFalse();
        assertThat(view.createdAt()).isEqualTo(CREATED);
        assertThat(view.updatedAt()).isEqualTo(NOW_MICROS);
        verify(repository).isNameTaken(userId, "queries", "new", viewId);
    }

    @Test
    void updateToTheDefaultLeavesTheViewItselfOutOfTheClearing() {
        owned(stored("a", true));

        assertThat(service.update(userId, viewId, command("a", STATE, true)).isDefault()).isTrue();

        verify(repository).clearDefault(userId, "queries", viewId);
    }

    @Test
    void updateRefusesANameOfAnotherView() {
        owned(stored("a", false));
        when(repository.isNameTaken(userId, "queries", "b", viewId)).thenReturn(true);

        assertThatThrownBy(() -> service.update(userId, viewId, command("b", STATE, false)))
                .isInstanceOf(SavedViewNameConflictException.class);
    }

    @Test
    void updateAndDeleteOfAViewTheUserDoesNotOwnAreNotFound() {
        when(repository.findByIdAndUserId(viewId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(userId, viewId, command("a", STATE, false)))
                .isInstanceOf(SavedViewNotFoundException.class);
        assertThatThrownBy(() -> service.delete(userId, viewId)).isInstanceOf(SavedViewNotFoundException.class);
        verify(repository, never()).findById(any());
        verify(repository, never()).delete(any());
    }

    @Test
    void deleteRemovesTheOwnedView() {
        var entity = stored("a", false);
        owned(entity);

        service.delete(userId, viewId);

        verify(repository).delete(entity);
    }

    private void refuses(SaveSavedViewCommand command, Reason reason) {
        clearInvocations(repository);
        assertThatThrownBy(() -> service.create(userId, command)).isInstanceOfSatisfying(
                SavedViewInvalidException.class, ex -> assertThat(ex.reason()).isEqualTo(reason));
        assertThatThrownBy(() -> service.update(userId, viewId, command)).isInstanceOfSatisfying(
                SavedViewInvalidException.class, ex -> assertThat(ex.reason()).isEqualTo(reason));
        verifyNoInteractions(repository);
    }

    private static Map<String, Object> nested(int levels) {
        Object value = 1;
        for (int i = 1; i < levels; i++) {
            value = List.of(value);
        }
        return Map.of("q", value);
    }

    private void owned(SavedViewEntity entity) {
        when(repository.findByIdAndUserId(viewId, userId)).thenReturn(Optional.of(entity));
    }

    private static SaveSavedViewCommand command(String name, Map<String, Object> state, boolean isDefault) {
        return new SaveSavedViewCommand(SavedViewList.QUERIES, name, state, isDefault);
    }

    private static DataIntegrityViolationException violation(String index) {
        return new DataIntegrityViolationException("could not execute statement", new IllegalStateException(
                "ERROR: duplicate key value violates unique constraint \"" + index + "\""));
    }

    private SavedViewEntity stored(String name, boolean isDefault) {
        var entity = new SavedViewEntity();
        entity.setId(viewId);
        entity.setUserId(userId);
        entity.setListKey("queries");
        entity.setName(name);
        entity.setState("{}");
        entity.setDefaultView(isDefault);
        entity.setCreatedAt(CREATED);
        entity.setUpdatedAt(CREATED);
        return entity;
    }
}
