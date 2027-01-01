package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.changeledger.api.RecordedValuesTable;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import com.bablsoft.accessflow.core.api.RecordedChangeValuesLookupService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class DefaultRecordedChangeValuesLookupService implements RecordedChangeValuesLookupService {

    private final DataChangeEntryRepository entryRepository;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Map<String, Long> countByRecordedTable(UUID organizationId, UUID datasourceId,
                                                  Collection<String> tables) {
        var wanted = tables.stream().map(DefaultRecordedChangeValuesLookupService::simpleName)
                .collect(Collectors.toSet());
        return entryRepository.summarizeAllValues(organizationId, datasourceId).stream()
                .filter(table -> wanted.contains(simpleName(table.tableName())))
                .collect(Collectors.toMap(RecordedValuesTable::tableName, RecordedValuesTable::entries,
                        Long::sum, LinkedHashMap::new));
    }

    /** The last part of a possibly qualified and quoted name, without quotes and in lower case. */
    static String simpleName(String table) {
        var name = new StringBuilder();
        char quote = 0;
        for (char c : table.toCharArray()) {
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    name.append(c);
                }
            } else if (c == '"' || c == '`') {
                quote = c;
            } else if (c == '.') {
                name.setLength(0);
            } else {
                name.append(c);
            }
        }
        return name.toString().strip().toLowerCase(Locale.ROOT);
    }
}
