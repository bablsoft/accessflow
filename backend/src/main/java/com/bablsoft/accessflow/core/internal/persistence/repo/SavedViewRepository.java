package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.core.internal.persistence.entity.SavedViewEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SavedViewRepository extends JpaRepository<SavedViewEntity, UUID> {

    @Query("""
            select v from SavedViewEntity v
            where v.userId = :userId and v.listKey = :listKey
            order by lower(v.name)
            """)
    List<SavedViewEntity> findAllOfList(@Param("userId") UUID userId, @Param("listKey") String listKey);

    Optional<SavedViewEntity> findByIdAndUserId(UUID id, UUID userId);

    long countByUserIdAndListKey(UUID userId, String listKey);

    /** Compares names as {@code uq_saved_views_user_list_name} does. */
    @Query("""
            select count(v) > 0 from SavedViewEntity v
            where v.userId = :userId and v.listKey = :listKey
              and lower(v.name) = lower(:name) and v.id <> :exceptId
            """)
    boolean isNameTaken(@Param("userId") UUID userId, @Param("listKey") String listKey,
                        @Param("name") String name, @Param("exceptId") UUID exceptId);

    /**
     * Clears the default of the list, except on the view that is about to be saved as the default. Its
     * entity is already loaded and would not see the change, so whether the flag survived would depend
     * on the rest of the row being written again.
     */
    @Modifying
    @Query("""
            update SavedViewEntity v set v.defaultView = false
            where v.userId = :userId and v.listKey = :listKey and v.defaultView = true and v.id <> :exceptId
            """)
    int clearDefault(@Param("userId") UUID userId, @Param("listKey") String listKey,
                     @Param("exceptId") UUID exceptId);

    /** Serializes one user's writes until the transaction ends; the cap per list has no index behind it. */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS l", nativeQuery = true)
    Integer lockWrites(@Param("key") long key);
}
