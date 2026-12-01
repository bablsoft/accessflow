package com.bablsoft.accessflow.proxy.internal.dryrun;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The forms a dialect's planner may print a bound value in other than its own text (#1094), so the
 * {@link BoundValueRedactor} can mask or refuse them.
 */
enum ValueConversions {

    /** The value is printed as it was bound, quoted and escaped. */
    NONE(null),

    /**
     * MySQL / MariaDB convert a string compared with a typed column: {@code '042'} with an
     * {@code INT} column prints as {@code 42} (caught by its numeric value), {@code '24'} with a
     * {@code YEAR} column as {@code 2024}, and {@code '20240101'} with a {@code DATE} column as
     * {@code DATE'2024-01-01'}.
     */
    MYSQL(Pattern.compile("(?<![\\p{L}\\p{N}_])(?:DATE|TIME|TIMESTAMP)\\s*'([^']*)'",
            Pattern.CASE_INSENSITIVE)) {
        @Override
        List<BigDecimal> numericAliases(BigDecimal value) {
            // YEAR maps a one- or two-digit value to 2000-2069 or 1970-1999.
            if (value.signum() < 0 || value.compareTo(BigDecimal.valueOf(99)) > 0
                    || value.stripTrailingZeros().scale() > 0) {
                return List.of();
            }
            int year = value.intValue();
            return List.of(BigDecimal.valueOf(year < 70 ? 2000 + year : 1900 + year));
        }
    };

    private final Pattern convertedLiteral;

    ValueConversions(Pattern convertedLiteral) {
        this.convertedLiteral = convertedLiteral;
    }

    /**
     * A typed literal the server may have converted a value into, or {@code null}. Its first group
     * is the literal's content, which may hold nothing but markers and punctuation.
     */
    Pattern convertedLiteral() {
        return convertedLiteral;
    }

    /** Other numbers the server may print a numeric value as. */
    List<BigDecimal> numericAliases(BigDecimal value) {
        return List.of();
    }
}
