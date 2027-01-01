package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.changeledger.api.RecordedValuesTable;
import com.bablsoft.accessflow.changeledger.internal.persistence.repo.DataChangeEntryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DefaultRecordedChangeValuesLookupServiceTest {

    private static final UUID ORG = UUID.randomUUID();
    private static final UUID DATASOURCE = UUID.randomUUID();

    @Mock private DataChangeEntryRepository entryRepository;
    @InjectMocks private DefaultRecordedChangeValuesLookupService service;

    private void recorded(String... names) {
        when(entryRepository.summarizeAllValues(ORG, DATASOURCE)).thenReturn(Stream.of(names)
                .map(name -> new RecordedValuesTable(name, 2, 9, Instant.EPOCH, Instant.EPOCH)).toList());
    }

    @Test
    void findsEverySpellingOfATableAndNamesItAsRecorded() {
        recorded("users", "PUBLIC.Users", "\"app\".\"Users\"", "`shop`.`users`", "user_roles", "orders");

        assertThat(service.countByRecordedTable(ORG, DATASOURCE, List.of("public.users")))
                .isEqualTo(Map.of("users", 2L, "PUBLIC.Users", 2L, "\"app\".\"Users\"", 2L,
                        "`shop`.`users`", 2L));
    }

    @Test
    void isEmptyWhenNothingMatches() {
        recorded("orders");

        assertThat(service.countByRecordedTable(ORG, DATASOURCE, List.of("users"))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '\'', value = {
            "users, users", "a.b.Users, users", "'\"a.b\"', a.b", "'\"s.x\".\"T.y\"', t.y",
            "'`db` . `T`', t", "'', ''"})
    void readsTheLastPartOfAName(String table, String expected) {
        assertThat(DefaultRecordedChangeValuesLookupService.simpleName(table)).isEqualTo(expected);
    }
}
