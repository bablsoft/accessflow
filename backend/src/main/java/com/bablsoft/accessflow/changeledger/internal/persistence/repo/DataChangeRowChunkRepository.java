package com.bablsoft.accessflow.changeledger.internal.persistence.repo;

import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeRowChunkEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface DataChangeRowChunkRepository extends JpaRepository<DataChangeRowChunkEntity, UUID> {

    /** The chunks holding any row from {@code from} up to but not including {@code to}. */
    @Query("""
            select c from DataChangeRowChunkEntity c
            where c.entryId = :entryId
              and c.firstRow < :to
              and c.firstRow + c.rowCount > :from
            order by c.firstRow
            """)
    List<DataChangeRowChunkEntity> findCovering(@Param("entryId") UUID entryId,
                                                @Param("from") int from, @Param("to") int to);
}
