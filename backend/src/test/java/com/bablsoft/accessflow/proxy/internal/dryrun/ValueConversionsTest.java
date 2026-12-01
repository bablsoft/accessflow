package com.bablsoft.accessflow.proxy.internal.dryrun;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ValueConversionsTest {

    @Test
    void noneHasNoConvertedFormsOrAliases() {
        assertThat(ValueConversions.NONE.convertedLiteral()).isNull();
        assertThat(ValueConversions.NONE.numericAliases(BigDecimal.valueOf(24))).isEmpty();
    }

    @Test
    void mysqlMapsATwoDigitValueToTheYearItBecomes() {
        assertThat(ValueConversions.MYSQL.numericAliases(BigDecimal.valueOf(24)))
                .containsExactly(BigDecimal.valueOf(2024));
        assertThat(ValueConversions.MYSQL.numericAliases(BigDecimal.ZERO))
                .containsExactly(BigDecimal.valueOf(2000));
        assertThat(ValueConversions.MYSQL.numericAliases(BigDecimal.valueOf(69)))
                .containsExactly(BigDecimal.valueOf(2069));
        assertThat(ValueConversions.MYSQL.numericAliases(BigDecimal.valueOf(70)))
                .containsExactly(BigDecimal.valueOf(1970));
        assertThat(ValueConversions.MYSQL.numericAliases(new BigDecimal("99.0")))
                .containsExactly(BigDecimal.valueOf(1999));
    }

    @Test
    void mysqlHasNoYearForAValueOutsideTwoDigits() {
        assertThat(ValueConversions.MYSQL.numericAliases(BigDecimal.valueOf(100))).isEmpty();
        assertThat(ValueConversions.MYSQL.numericAliases(new BigDecimal("2.5"))).isEmpty();
        assertThat(ValueConversions.MYSQL.numericAliases(BigDecimal.valueOf(-1))).isEmpty();
    }

    @Test
    void mysqlCapturesTheContentOfATemporalLiteral() {
        var literal = ValueConversions.MYSQL.convertedLiteral()
                .matcher("(`t`.`d` = date '2024-01-01') and (x_TIMESTAMP'y')");

        assertThat(literal.find()).isTrue();
        assertThat(literal.group(1)).isEqualTo("2024-01-01");
        assertThat(literal.find()).isFalse();
    }
}
