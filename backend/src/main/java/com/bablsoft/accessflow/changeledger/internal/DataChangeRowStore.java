package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.changeledger.internal.persistence.entity.DataChangeRowChunkEntity;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeRowChunkRepository;
import com.bablsoft.accessflow.core.api.CredentialEncryptionService;
import com.bablsoft.accessflow.proxy.api.DataChange;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Keeps the rows of an entry in encrypted chunks, so that reading a page decrypts little more. */
@Component
@RequiredArgsConstructor
class DataChangeRowStore {

    static final int MAX_CHUNK_ROWS = 100;
    static final long MAX_CHUNK_CHARS = 256 * 1024;

    private final DataChangeRowChunkRepository chunkRepository;
    private final CredentialEncryptionService encryptionService;
    private final ObjectMapper objectMapper;

    void save(UUID entryId, List<DataChange.Row> rows) {
        var chunks = new ArrayList<DataChangeRowChunkEntity>();
        int first = 0;
        long chars = 0;
        for (int i = 0; i < rows.size(); i++) {
            long size = size(rows.get(i));
            if (i > first && (i - first == MAX_CHUNK_ROWS || chars + size > MAX_CHUNK_CHARS)) {
                chunks.add(chunk(entryId, first, rows.subList(first, i)));
                first = i;
                chars = 0;
            }
            chars += size;
        }
        if (first < rows.size()) {
            chunks.add(chunk(entryId, first, rows.subList(first, rows.size())));
        }
        chunkRepository.saveAll(chunks);
    }

    /** The rows from {@code from} up to but not including {@code to}. */
    List<DataChange.Row> load(UUID entryId, int from, int to) {
        var rows = new ArrayList<DataChange.Row>();
        for (var chunk : chunkRepository.findCovering(entryId, from, to)) {
            var chunkRows = objectMapper.readValue(
                    encryptionService.decrypt(chunk.getRowsEncrypted()), DataChange.Row[].class);
            int start = Math.max(0, from - chunk.getFirstRow());
            int end = Math.min(chunkRows.length, to - chunk.getFirstRow());
            rows.addAll(List.of(chunkRows).subList(start, end));
        }
        return rows;
    }

    private DataChangeRowChunkEntity chunk(UUID entryId, int firstRow, List<DataChange.Row> rows) {
        var entity = new DataChangeRowChunkEntity();
        entity.setId(UUID.randomUUID());
        entity.setEntryId(entryId);
        entity.setFirstRow(firstRow);
        entity.setRowCount(rows.size());
        entity.setRowsEncrypted(encryptionService.encrypt(objectMapper.writeValueAsString(rows)));
        return entity;
    }

    private static long size(DataChange.Row row) {
        return size(row.before()) + (row.after() == null ? 0 : size(row.after()));
    }

    private static long size(List<String> values) {
        return values.stream().mapToLong(value -> value == null ? 0 : value.length()).sum();
    }
}
