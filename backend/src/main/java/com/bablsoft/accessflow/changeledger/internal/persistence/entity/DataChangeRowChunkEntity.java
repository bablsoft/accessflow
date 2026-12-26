package com.bablsoft.accessflow.changeledger.internal.persistence.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Access;
import jakarta.persistence.AccessType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** Consecutive rows of one entry, encrypted together. Deleted with the entry by the database. */
@Entity
@Table(name = "data_change_row_chunks")
@Access(AccessType.FIELD)
@Getter
@Setter
@NoArgsConstructor
public class DataChangeRowChunkEntity {

    @Id
    private UUID id;

    @Column(name = "entry_id", nullable = false, updatable = false)
    private UUID entryId;

    @Column(name = "first_row", nullable = false, updatable = false)
    private int firstRow;

    @Column(name = "row_count", nullable = false, updatable = false)
    private int rowCount;

    @JsonIgnore
    @Column(name = "rows_encrypted", nullable = false, updatable = false, columnDefinition = "text")
    private String rowsEncrypted;
}
