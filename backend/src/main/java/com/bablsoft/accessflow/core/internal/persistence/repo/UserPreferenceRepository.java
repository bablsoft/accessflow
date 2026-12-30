package com.bablsoft.accessflow.core.internal.persistence.repo;

import com.bablsoft.accessflow.core.internal.persistence.entity.UserPreferenceEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface UserPreferenceRepository extends JpaRepository<UserPreferenceEntity, UUID> {

    /**
     * Creates the user's empty document unless there is one, so that the caller always has a row to
     * lock. Does nothing for a user who does not exist.
     */
    @Modifying
    @Query(value = """
            INSERT INTO user_preferences (user_id)
            SELECT id FROM users WHERE id = :userId
            ON CONFLICT (user_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("userId") UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from UserPreferenceEntity p where p.userId = :userId")
    Optional<UserPreferenceEntity> findByUserIdForUpdate(@Param("userId") UUID userId);
}
