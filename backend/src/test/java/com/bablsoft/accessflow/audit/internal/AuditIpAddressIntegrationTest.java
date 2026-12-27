package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.audit.api.AuditAction;
import com.bablsoft.accessflow.audit.api.AuditEntry;
import com.bablsoft.accessflow.audit.api.AuditLogService;
import com.bablsoft.accessflow.audit.api.AuditResourceType;
import com.bablsoft.accessflow.audit.internal.persistence.repo.AuditLogRepository;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Holds {@link AuditIpAddress} to the database it writes for: what it prints for an address is what
 * PostgreSQL prints for it, so a row's HMAC covers the text the verifier reads back.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
class AuditIpAddressIntegrationTest {

    /**
     * Group values that reach every printing rule: a leading zero digit, a full group, and
     * {@code ffff} in the sixth group, which with five zero groups before it makes an IPv4-mapped
     * address.
     */
    private static final int[][] GROUP_VALUES = {
            {0x1, 0x1, 0x1, 0x1, 0x1, 0x1, 0x1, 0x1},
            {0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff},
            {0x2001, 0xdb8, 0x85a3, 0x8, 0xa0b, 0xffff, 0xc0a8, 0x101},
            {0xabcd, 0x12, 0x3, 0xfff, 0x1000, 0x10, 0x7f00, 0xff},
    };

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired AuditLogService auditLogService;
    @Autowired AuditChainHasher hasher;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired OrganizationRepository organizationRepository;

    @Test
    void printsEveryShapeOfIpv6AddressTheWayPostgresqlDoes() {
        var written = new ArrayList<String>();
        for (var words : everyZeroPattern()) {
            written.add(groups(words, "%x"));
            written.add(groups(words, "%04X"));
            written.add(dottedTail(words));
            // and the spelling with "::" at whatever place this address has it, in both cases
            var printed = AuditIpAddress.canonical(groups(words, "%x"));
            written.add(printed);
            written.add(printed.toUpperCase(Locale.ROOT));
        }

        assertThat(mismatches(written)).isEmpty();
    }

    @Test
    void printsIpv4AddressesTheWayPostgresqlDoes() {
        var written = new ArrayList<String>();
        for (int octet : new int[] {0, 1, 9, 10, 99, 100, 127, 199, 200, 249, 250, 255}) {
            written.add(octet + ".0.0.0");
            written.add("10." + octet + ".0." + octet);
            written.add("203.0.113." + octet);
        }

        assertThat(mismatches(written)).isEmpty();
    }

    /** The end the rule exists for: rows written with these addresses verify. */
    @Test
    void aChainOfRowsWithEveryShapeOfAddressVerifies() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Addresses " + org.getId());
        org.setSlug("addresses-" + org.getId());
        organizationRepository.save(org);
        var addresses = everyZeroPattern(GROUP_VALUES[2]);

        for (var words : addresses) {
            auditLogService.record(new AuditEntry(AuditAction.USER_LOGIN, AuditResourceType.USER, null,
                    org.getId(), null, Map.of(), groups(words, "%x"), null));
        }

        var result = auditLogService.verify(org.getId(), null, null);
        assertThat(result.firstBadReason()).isNull();
        assertThat(result.ok()).isTrue();
        assertThat(result.rowsChecked()).isEqualTo(addresses.size());
        // verify() also accepts the spelling these addresses were passed in, for rows written before
        // record() respelled them, so each hash is held to its row exactly as the row is read back.
        var rows = auditLogRepository.findForVerification(
                AuditLogSpecifications.forVerification(org.getId(), null, null));
        assertThat(rows).hasSameSizeAs(addresses).allSatisfy(row ->
                assertThat(hasher.hash(row, row.getPreviousHash())).isEqualTo(row.getCurrentHash()));
    }

    /** Each written address with what the two sides print for it, where they differ. */
    private List<String> mismatches(List<String> written) {
        var printedByPostgresql = jdbcTemplate.queryForList(
                "SELECT host(v::inet) FROM unnest(string_to_array(?, ',')) WITH ORDINALITY AS t(v, n) "
                        + "ORDER BY n", String.class, String.join(",", written));
        assertThat(printedByPostgresql).hasSameSizeAs(written);
        return IntStream.range(0, written.size())
                .filter(i -> !printedByPostgresql.get(i).equals(AuditIpAddress.canonical(written.get(i))))
                .mapToObj(i -> written.get(i) + ": PostgreSQL prints " + printedByPostgresql.get(i)
                        + ", AuditIpAddress prints " + AuditIpAddress.canonical(written.get(i)))
                .toList();
    }

    private static List<int[]> everyZeroPattern() {
        var addresses = new ArrayList<int[]>();
        for (var values : GROUP_VALUES) {
            addresses.addAll(everyZeroPattern(values));
        }
        return addresses;
    }

    /** All 256 ways the eight groups of {@code values} can be zero or not. */
    private static List<int[]> everyZeroPattern(int[] values) {
        var addresses = new ArrayList<int[]>();
        for (int zeros = 0; zeros < 256; zeros++) {
            var words = new int[8];
            for (int i = 0; i < words.length; i++) {
                words[i] = (zeros >> i & 1) == 1 ? 0 : values[i];
            }
            addresses.add(words);
        }
        return addresses;
    }

    private static String groups(int[] words, String format) {
        return IntStream.of(words).mapToObj(word -> String.format(format, word))
                .collect(Collectors.joining(":"));
    }

    /** The same address with its last 32 bits written as an IPv4 address. */
    private static String dottedTail(int[] words) {
        return IntStream.range(0, 6).mapToObj(i -> Integer.toHexString(words[i]))
                .collect(Collectors.joining(":"))
                + ":" + (words[6] >> 8) + "." + (words[6] & 0xff) + "." + (words[7] >> 8) + "." + (words[7] & 0xff);
    }
}
