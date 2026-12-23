package com.bablsoft.accessflow.requestgroups.internal.persistence.repo;

import com.bablsoft.accessflow.requestgroups.internal.persistence.entity.RequestGroupItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface RequestGroupItemRepository extends JpaRepository<RequestGroupItemEntity, UUID> {

    List<RequestGroupItemEntity> findByGroupIdOrderBySequenceOrderAsc(UUID groupId);

    /**
     * Bulk delete that runs immediately, so replacing a draft's members under the same
     * {@code sequence_order} values in one transaction never trips the unique constraint (a derived
     * entity delete would be queued behind the new INSERTs at flush time).
     */
    @Modifying
    @Query("delete from RequestGroupItemEntity i where i.groupId = :groupId")
    void deleteByGroupId(@Param("groupId") UUID groupId);
}
