package com.bablsoft.accessflow.core.api;

import java.util.List;
import java.util.UUID;

/**
 * Named views of a list — filters, sort and hidden columns — each visible to its owner only (#1505).
 *
 * <p>The state of a view is opaque: it is never an input to a list query or to an authorization
 * decision, and it never holds secrets, SQL or result data. A view of another user is reported
 * exactly like one that does not exist.
 */
public interface SavedViewService {

    /** Returns the user's views of the list, ordered by name without regard to case. */
    List<SavedViewView> list(UUID userId, SavedViewList list);

    /**
     * Creates a view. When it is the default, the previous default of the list stops being one.
     *
     * @throws SavedViewInvalidException       if the name or the state is refused
     * @throws SavedViewLimitExceededException if the user has the maximum number of views of the list
     * @throws SavedViewNameConflictException  if the user has a view of the list with this name
     * @throws UserNotFoundException           if the user does not exist
     */
    SavedViewView create(UUID userId, SaveSavedViewCommand command);

    /**
     * Replaces the name, the state and the default flag. The view stays on its list, whatever the
     * command names.
     *
     * @throws SavedViewInvalidException      if the name or the state is refused
     * @throws SavedViewNotFoundException     if the user has no such view
     * @throws SavedViewNameConflictException if another view of the user on the list has this name
     */
    SavedViewView update(UUID userId, UUID viewId, SaveSavedViewCommand command);

    /** @throws SavedViewNotFoundException if the user has no such view */
    void delete(UUID userId, UUID viewId);
}
