package com.bablsoft.accessflow.core.internal;

import com.bablsoft.accessflow.core.api.SaveSavedViewCommand;
import com.bablsoft.accessflow.core.api.SavedViewInvalidException;
import com.bablsoft.accessflow.core.api.SavedViewInvalidException.Reason;
import com.bablsoft.accessflow.core.api.SavedViewLimitExceededException;
import com.bablsoft.accessflow.core.api.SavedViewList;
import com.bablsoft.accessflow.core.api.SavedViewNameConflictException;
import com.bablsoft.accessflow.core.api.SavedViewNotFoundException;
import com.bablsoft.accessflow.core.api.SavedViewService;
import com.bablsoft.accessflow.core.api.SavedViewView;
import com.bablsoft.accessflow.core.api.UserNotFoundException;
import com.bablsoft.accessflow.core.internal.persistence.entity.SavedViewEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.SavedViewRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
class DefaultSavedViewService implements SavedViewService {

    static final int MAX_VIEWS_PER_LIST = 20;
    static final int MAX_NAME_LENGTH = 80;
    static final int MAX_STATE_BYTES = 8 * 1024;
    /**
     * Far below the 500 levels Jackson reads and writes: a list of views nests a state one level deeper
     * than the request that saved it, so a state at that limit could be stored but never listed.
     */
    static final int MAX_STATE_DEPTH = 32;

    private static final String NAME_UNIQUE_INDEX = "uq_saved_views_user_list_name";

    private final SavedViewRepository savedViewRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    private final OpaqueJson json;

    DefaultSavedViewService(SavedViewRepository savedViewRepository, UserRepository userRepository,
                            ObjectMapper objectMapper, Clock clock) {
        this.savedViewRepository = savedViewRepository;
        this.userRepository = userRepository;
        this.clock = clock;
        this.json = new OpaqueJson(objectMapper);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SavedViewView> list(UUID userId, SavedViewList list) {
        return savedViewRepository.findAllOfList(userId, list.key()).stream()
                .map(entity -> toView(entity, json.readObject(entity.getState())))
                .toList();
    }

    @Override
    @Transactional
    public SavedViewView create(UUID userId, SaveSavedViewCommand command) {
        var name = requireValidName(command.name());
        requireValidState(command.state());
        lockWrites(userId);
        if (!userRepository.existsById(userId)) {
            throw new UserNotFoundException(userId);
        }
        var listKey = command.list().key();
        if (savedViewRepository.countByUserIdAndListKey(userId, listKey) >= MAX_VIEWS_PER_LIST) {
            throw new SavedViewLimitExceededException(MAX_VIEWS_PER_LIST);
        }
        var now = now();
        var entity = new SavedViewEntity();
        entity.setId(UUID.randomUUID());
        entity.setUserId(userId);
        entity.setListKey(listKey);
        entity.setCreatedAt(now);
        return save(entity, name, command, now);
    }

    @Override
    @Transactional
    public SavedViewView update(UUID userId, UUID viewId, SaveSavedViewCommand command) {
        var name = requireValidName(command.name());
        requireValidState(command.state());
        lockWrites(userId);
        return save(requireOwned(userId, viewId), name, command, now());
    }

    @Override
    @Transactional
    public void delete(UUID userId, UUID viewId) {
        lockWrites(userId);
        savedViewRepository.delete(requireOwned(userId, viewId));
    }

    private SavedViewView save(SavedViewEntity entity, String name, SaveSavedViewCommand command, Instant now) {
        if (savedViewRepository.isNameTaken(entity.getUserId(), entity.getListKey(), name, entity.getId())) {
            throw new SavedViewNameConflictException();
        }
        if (command.isDefault()) {
            // Before the flag is set: the index allows one default at any moment.
            savedViewRepository.clearDefault(entity.getUserId(), entity.getListKey(), entity.getId());
        }
        entity.setName(name);
        entity.setState(json.write(command.state()));
        entity.setDefaultView(command.isDefault());
        entity.setUpdatedAt(now);
        try {
            return toView(savedViewRepository.saveAndFlush(entity), command.state());
        } catch (DataIntegrityViolationException ex) {
            var cause = ex.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains(NAME_UNIQUE_INDEX)) {
                throw new SavedViewNameConflictException();
            }
            throw ex;
        }
    }

    private SavedViewEntity requireOwned(UUID userId, UUID viewId) {
        return savedViewRepository.findByIdAndUserId(viewId, userId)
                .orElseThrow(() -> new SavedViewNotFoundException(viewId));
    }

    private void lockWrites(UUID userId) {
        savedViewRepository.lockWrites(userId.getMostSignificantBits() ^ userId.getLeastSignificantBits());
    }

    // PostgreSQL keeps microseconds: the answer to a write and a later read must name the same instant.
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static String requireValidName(String name) {
        var stripped = name == null ? "" : name.strip();
        if (stripped.isEmpty() || stripped.length() > MAX_NAME_LENGTH || !OpaqueJson.isStorable(stripped)) {
            throw new SavedViewInvalidException(Reason.NAME_INVALID);
        }
        return stripped;
    }

    private void requireValidState(Map<String, Object> state) {
        if (state == null || OpaqueJson.isDeeperThan(MAX_STATE_DEPTH, state) || !OpaqueJson.isStorable(state)) {
            throw new SavedViewInvalidException(Reason.STATE_INVALID);
        }
        if (json.sizeOf(state) > MAX_STATE_BYTES) {
            throw new SavedViewInvalidException(Reason.STATE_TOO_LARGE);
        }
    }

    private static SavedViewView toView(SavedViewEntity entity, Map<String, Object> state) {
        return new SavedViewView(entity.getId(), SavedViewList.fromKey(entity.getListKey()), entity.getName(),
                Collections.unmodifiableMap(state), entity.isDefaultView(), entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
