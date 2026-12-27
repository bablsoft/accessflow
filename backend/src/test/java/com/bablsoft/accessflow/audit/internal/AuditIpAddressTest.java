package com.bablsoft.accessflow.audit.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class AuditIpAddressTest {

    @Test
    void nullHasNoAddress() {
        assertThat(AuditIpAddress.canonical(null)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0", "1.2.3.4", "10.0.0.1", "127.0.0.1", "203.0.113.5",
            "255.255.255.255", "100.64.0.9"})
    void anIpv4AddressIsReturnedAsWritten(String address) {
        assertThat(AuditIpAddress.canonical(address)).isEqualTo(address);
    }

    @Test
    void surroundingWhitespaceIsNotPartOfTheAddress() {
        assertThat(AuditIpAddress.canonical("  203.0.113.5\t")).isEqualTo("203.0.113.5");
        assertThat(AuditIpAddress.canonical(" 2001:db8::1 ")).isEqualTo("2001:db8::1");
    }

    /** Each expected form was printed by PostgreSQL 18 for the address on its left. */
    @ParameterizedTest
    @CsvSource({
            "::, ::",
            "::1, ::1",
            "1::, 1::",
            "0:0:0:0:0:0:0:0, ::",
            "0:0:0:0:0:0:0:1, ::1",
            "1:0:0:0:0:0:0:0, 1::",
            "2001:DB8::1, 2001:db8::1",
            "2001:0db8::0001, 2001:db8::1",
            "2001:db8:0:0:0:0:0:1, 2001:db8::1",
            "2001:db8:0:0:1:0:0:1, 2001:db8::1:0:0:1",
            "1:0:0:2:0:0:0:3, 1:0:0:2::3",
            "1:0:0:0:2:0:0:3, 1::2:0:0:3",
            "0:1:0:0:0:0:0:0, 0:1::",
            "1:2:3:4:5:6:7:8, 1:2:3:4:5:6:7:8",
            "1:2:3:4:5:6:7::, 1:2:3:4:5:6:7:0",
            "::2:3:4:5:6:7:8, 0:2:3:4:5:6:7:8",
            "1:2:3:4:5:6::8, 1:2:3:4:5:6:0:8",
            "1:0:3:4:5:6:7:8, 1:0:3:4:5:6:7:8",
            "FFFF:FFFF:FFFF:FFFF:FFFF:FFFF:FFFF:FFFF, ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
            "::ffff:203.0.113.5, ::ffff:203.0.113.5",
            "::FFFF:203.0.113.5, ::ffff:203.0.113.5",
            "0:0:0:0:0:ffff:102:304, ::ffff:1.2.3.4",
            "::ffff:0:0, ::ffff:0.0.0.0",
            "::1.2.3.4, ::1.2.3.4",
            "0:0:0:0:0:0:1.2.3.4, ::1.2.3.4",
            "::0.1.0.0, ::0.1.0.0",
            "::1:0, ::0.1.0.0",
            "::5, ::5",
            "1:2:3:4:5:6:1.2.3.4, 1:2:3:4:5:6:102:304",
            "::ffff:1:2:3, ::ffff:1:2:3"})
    void anIpv6AddressIsPrintedTheWayPostgresqlPrintsIt(String written, String printed) {
        assertThat(AuditIpAddress.canonical(written)).isEqualTo(printed);
    }

    @ParameterizedTest
    @CsvSource({
            "fe80::1%eth0, fe80::1",
            "fe80:0:0:0:0:0:0:1%en0, fe80::1",
            "fe80::1%5, fe80::1",
            "fe80::1%br-0a1b2c, fe80::1",
            "fe80::1%eth0.100, fe80::1",
            "fe80::1%eth0:1, fe80::1",
            "::ffff:1.2.3.4%lo0, ::ffff:1.2.3.4"})
    void theZoneOfAScopedAddressIsDropped(String written, String printed) {
        assertThat(AuditIpAddress.canonical(written)).isEqualTo(printed);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // not an address at all
            "", " ", "x", "unknown", "_hidden", "localhost", "example.com", "db.de", "abcd", "' OR 1=1 --",
            // IPv4: wrong number of parts, out of range, another base, signs
            "1", "1.2", "1.2.3", "1.2.3.4.5", "1.2.3.", ".1.2.3", "1..2.3", "256.1.1.1", "1.2.3.256",
            "1234.1.1.1", "0x7f.0.0.1", "0x7f.1", "2130706433", "+1.2.3.4", "-1.2.3.4", "1.2.3.4x",
            // IPv4 with leading zeros: decimal to PostgreSQL, octal to inet_aton
            "010.001.002.003", "1.2.3.04", "00.0.0.0",
            // a prefix length, a port, brackets: not one host address
            "203.0.113.5/32", "203.0.113.5/24", "10.1/16", "2001:db8::1/64", "::/0", "203.0.113.5:8080",
            "[2001:db8::1]", "[2001:db8::1]:8080", "[::1]",
            // several values
            "203.0.113.5, 10.0.0.1", "203.0.113.5 10.0.0.1",
            // IPv6: malformed groups and colons
            ":", ":1", "1:", "::1:", ":::", "1:::2", "1::2::3", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9",
            "1:2:3:4:5:6:7:8::", "::1:2:3:4:5:6:7:8", "1:2:3:4:5:6:7::8", "00001::", "12345::", "g::",
            "2001:db8::zz", "2001:db8:::1",
            // IPv6: the dotted part is last, complete, and fits
            "1.2.3.4::", "::1.2.3.4:5", "::1.2.3", "::1.2.3.4.5", "::256.1.1.1", "::01.2.3.4",
            "1:2:3:4:5:6:7:1.2.3.4", "1:2:3:4:5:1.2.3.4",
            // a zone needs an address and a name
            "%eth0", "fe80::1%", "fe80::1%eth0%1", "fe80::1%eth 0", "fe80::1%eth0/64", "1.2.3.4%eth0"})
    void anythingElseIsNotAnAddress(String value) {
        assertThat(AuditIpAddress.canonical(value)).isNull();
    }

    @Test
    void digitsOfAnotherScriptAreNotDigits() {
        // ARABIC-INDIC DIGIT THREE and FULLWIDTH DIGIT ONE: Character.isDigit is true for both.
        assertThat(AuditIpAddress.canonical("\u0663.1.1.1")).isNull();
        assertThat(AuditIpAddress.canonical("\uFF11.1.1.1")).isNull();
        assertThat(AuditIpAddress.canonical("2001:db8::\uFF11")).isNull();
    }

    @Test
    void aLongValueIsRefusedWithoutBeingAnAddress() {
        assertThat(AuditIpAddress.canonical("9".repeat(4_000))).isNull();
        assertThat(AuditIpAddress.canonical("1:".repeat(4_000))).isNull();
        assertThat(AuditIpAddress.canonical("1.".repeat(4_000))).isNull();
    }

    @Test
    void nothingLongerThan128CharactersIsRead() {
        assertThat(AuditIpAddress.canonical("fe80::1%" + "a".repeat(120))).isEqualTo("fe80::1");
        assertThat(AuditIpAddress.canonical("fe80::1%" + "a".repeat(121))).isNull();
        assertThat(AuditIpAddress.canonical(" ".repeat(122) + "1.2.3.4")).isNull();
    }

    // record() calls this on every audit write, so it has to answer for any string at all.
    @Test
    void anyStringGetsAnAnswerAndTheAnswerIsAnAddressOrNothing() {
        var random = new Random(20261227);
        var alphabet = "0123456789abcdefABCDEF::::....%/[] xgG-_@\t,\u0000\u00e9\uFF11\uD83D";
        for (int i = 0; i < 200_000; i++) {
            var value = new StringBuilder();
            for (int length = random.nextInt(48); length > 0; length--) {
                value.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }

            var printed = AuditIpAddress.canonical(value.toString());

            if (printed != null) {
                assertThat(printed).as("printed for [%s]", value).matches("[0-9a-f:.]{2,39}");
                assertThat(AuditIpAddress.canonical(printed)).isEqualTo(printed);
            }
        }
    }

    @Test
    void theResultIsStable() {
        for (var written : new String[] {"2001:DB8:0:0:0:0:0:1", "::FFFF:1.2.3.4", "0:0:0:0:0:0:0:0",
                "1:0:0:2:0:0:0:3", "203.0.113.5", "::0.1.0.0"}) {
            var printed = AuditIpAddress.canonical(written);
            assertThat(printed).isNotNull();
            assertThat(AuditIpAddress.canonical(printed)).isEqualTo(printed);
        }
    }
}
