package com.bablsoft.accessflow.changeledger.internal;

import com.bablsoft.accessflow.core.api.DbType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ChangeLedgerEnginesTest {

    @ParameterizedTest
    @EnumSource(DbType.class)
    void onlyTheTestedEnginesAreSupported(DbType dbType) {
        assertThat(ChangeLedgerEngines.supports(dbType))
                .isEqualTo(Set.of(DbType.POSTGRESQL, DbType.MYSQL, DbType.MARIADB).contains(dbType));
    }
}
