package com.bablsoft.accessflow.audit.internal;

import com.bablsoft.accessflow.audit.internal.persistence.entity.AuditLogEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuditChainHasherTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final byte[] keyA = repeat((byte) 0x01, 32);
    private final byte[] keyB = repeat((byte) 0x02, 32);
    private final AuditChainHasher hasherA = new AuditChainHasher(keyA, mapper);
    private final AuditChainHasher hasherB = new AuditChainHasher(keyB, mapper);

    @Test
    void rejectsShortKey() {
        assertThatThrownBy(() -> new AuditChainHasher(new byte[31], mapper))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuditChainHasher(null, mapper))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hashIsDeterministicForSameInput() {
        var row = baseRow();
        var first = hasherA.hash(row, null);
        var second = hasherA.hash(row, null);
        assertThat(first).hasSize(32).isEqualTo(second);
    }

    @Test
    void differentKeyProducesDifferentHash() {
        var row = baseRow();
        assertThat(hasherA.hash(row, null)).isNotEqualTo(hasherB.hash(row, null));
    }

    @Test
    void previousHashChangesCurrentHash() {
        var row = baseRow();
        var withoutPrev = hasherA.hash(row, null);
        var withPrev = hasherA.hash(row, repeat((byte) 0x42, 32));
        assertThat(withoutPrev).isNotEqualTo(withPrev);
    }

    @Test
    void nullActorAndNullableFieldsAreHandled() {
        var row = baseRow();
        row.setActorId(null);
        row.setResourceId(null);
        row.setIpAddress(null);
        row.setUserAgent(null);
        // Should not throw and should produce a 32-byte digest.
        assertThat(hasherA.hash(row, null)).hasSize(32);
    }

    @Test
    void metadataKeyOrderDoesNotAffectHash() {
        var first = baseRow();
        first.setMetadata("{\"a\":1,\"b\":2}");
        var second = baseRow();
        second.setMetadata("{\"b\":2,\"a\":1}");
        assertThat(hasherA.hash(first, null)).isEqualTo(hasherA.hash(second, null));
    }

    @Test
    void nestedMetadataIsNormalised() {
        var first = baseRow();
        first.setMetadata("{\"o\":{\"x\":1,\"y\":2},\"a\":[1,2]}");
        var second = baseRow();
        second.setMetadata("{\"a\":[1,2],\"o\":{\"y\":2,\"x\":1}}");
        assertThat(hasherA.hash(first, null)).isEqualTo(hasherA.hash(second, null));
    }

    @Test
    void changingMetadataValueChangesHash() {
        var first = baseRow();
        first.setMetadata("{\"a\":1}");
        var second = baseRow();
        second.setMetadata("{\"a\":2}");
        assertThat(hasherA.hash(first, null)).isNotEqualTo(hasherA.hash(second, null));
    }

    @Test
    void blankMetadataIsTreatedAsEmptyObject() {
        var first = baseRow();
        first.setMetadata("");
        var second = baseRow();
        second.setMetadata("{}");
        assertThat(hasherA.hash(first, null)).isEqualTo(hasherA.hash(second, null));
    }

    @Test
    void changingAnyFieldChangesHash() {
        var base = baseRow();
        var ref = hasherA.hash(base, null);

        var changedAction = baseRow();
        changedAction.setAction("QUERY_REJECTED");
        assertThat(hasherA.hash(changedAction, null)).isNotEqualTo(ref);

        var changedTime = baseRow();
        changedTime.setCreatedAt(Instant.parse("2026-01-01T00:00:01Z"));
        assertThat(hasherA.hash(changedTime, null)).isNotEqualTo(ref);

        var changedActor = baseRow();
        changedActor.setActorId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        assertThat(hasherA.hash(changedActor, null)).isNotEqualTo(ref);
    }

    @Test
    void aRowVerifiesAgainstTheHashItCarries() {
        var previous = repeat((byte) 0x42, 32);
        var row = baseRow();
        row.setCurrentHash(hasherA.hash(row, previous));

        assertThat(hasherA.verifies(row, previous)).isTrue();
        assertThat(hasherB.verifies(row, previous)).isFalse();
        assertThat(hasherA.verifies(row, null)).isFalse();
        assertThat(hasherA.verifies(row, repeat((byte) 0x43, 32))).isFalse();

        var anchor = baseRow();
        anchor.setCurrentHash(hasherA.hash(anchor, null));
        assertThat(hasherA.verifies(anchor, null)).isTrue();
        assertThat(hasherA.verifies(anchor, previous)).isFalse();
    }

    @Test
    void aRowWithoutAHashDoesNotVerify() {
        var earlier = rowHashedOver("0:0:0:0:0:0:0:1", "::1", null);
        earlier.setCurrentHash(null);

        assertThat(hasherA.verifies(baseRow(), null)).isFalse();
        assertThat(hasherA.verifies(earlier, null)).isFalse();
    }

    @Test
    void aRowWhoseAddressWasChangedDoesNotVerify() {
        for (var changedTo : new String[] {"10.0.0.2", "::ffff:10.0.0.1", "::10.0.0.1", "a00:1::", null}) {
            var row = baseRow();
            row.setCurrentHash(hasherA.hash(row, null));
            row.setIpAddress(changedTo);

            assertThat(hasherA.verifies(row, null)).as("10.0.0.1 changed to %s", changedTo).isFalse();
        }
    }

    // Before addresses were written the way PostgreSQL prints them, a row was hashed over the text
    // the request carried. An IPv6 client connected directly arrived as java.net prints it.
    @ParameterizedTest
    @CsvSource({
            "0:0:0:0:0:0:0:1, ::1",
            "0:0:0:0:0:0:0:0, ::",
            "2001:db8:0:0:0:0:0:1, 2001:db8::1",
            "fd00:0:0:1:0:0:0:9, fd00:0:0:1::9",
            "fe80:0:0:0:1:2:3:4, fe80::1:2:3:4",
            "0:0:0:0:0:0:102:304, ::1.2.3.4"})
    void aRowHashedAsAnIpv6PeerArrivedVerifiesAsPostgresqlReturnsIt(String hashedOver, String readBack) {
        var previous = repeat((byte) 0x42, 32);

        assertThat(hasherA.verifies(rowHashedOver(hashedOver, readBack, previous), previous)).isTrue();
        assertThat(hasherA.verifies(rowHashedOver(hashedOver, readBack, null), null)).isTrue();
    }

    // Only that one spelling: it is the one the backend produced itself. A forwarded value could
    // be spelled without end, and such a row is reported as it always was.
    @ParameterizedTest
    @CsvSource({
            "2001:DB8::1, 2001:db8::1",
            "2001:DB8:0:0:0:0:0:1, 2001:db8::1",
            "2001:0db8:0:0:0:0:0:1, 2001:db8::1",
            "2001:0db8:0000:0000:0000:0000:0000:0001, 2001:db8::1",
            "0:0:0:0:0:ffff:1.2.3.4, ::ffff:1.2.3.4",
            "2001:db8::0:1, 2001:db8::1",
            "2001:db8:0::1, 2001:db8::1",
            "0:0:0:0:0:0:0:1%lo0, ::1",
            "::1/128, ::1",
            "0:0:0:0:0:0:0:1/128, ::1",
            "::FFFF:203.0.113.5, ::ffff:203.0.113.5",
            "::ffff:cb00:7105, ::ffff:203.0.113.5",
            "203.0.113.5/32, 203.0.113.5",
            "010.001.002.003, 10.1.2.3"})
    void noOtherEarlierSpellingVerifies(String hashedOver, String readBack) {
        assertThat(hasherA.verifies(rowHashedOver(hashedOver, readBack, null), null)).isFalse();
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {
            "2001:db8:0:0:0:0:0:1, 2001:db8::2",
            "2001:db8:0:0:0:0:0:1, 2001:db8::1:0",
            "0:0:0:0:0:0:0:1, ::",
            "0:0:0:0:0:0:0:1, 0.0.0.1",
            "0:0:0:0:0:0:0:1, ::0.0.0.1",
            "0:0:0:0:0:0:0:1, NULL",
            "0:0:0:0:0:ffff:102:304, 1.2.3.4",
            "1:2:3:4:5:6:7:8, 1:2:3:4:5:6:7:9"})
    void theEarlierSpellingVerifiesNoOtherAddress(String hashedOver, String readBack) {
        assertThat(hasherA.verifies(rowHashedOver(hashedOver, readBack, null), null)).isFalse();
    }

    // The second comparison is for a row that holds an address PostgreSQL shortened, and for nothing
    // else: a row hashed without an address does not verify once it has one.
    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "1:2:3:4:5:6:7:8", "::1", "2001:db8::1", "::ffff:10.0.0.1"})
    void aRowHashedWithoutAnAddressDoesNotVerifyWithOne(String readBack) {
        var previous = repeat((byte) 0x42, 32);

        assertThat(hasherA.verifies(rowHashedOver(null, readBack, null), null)).isFalse();
        assertThat(hasherA.verifies(rowHashedOver(null, readBack, previous), previous)).isFalse();
        assertThat(hasherA.verifies(rowHashedOver(null, null, previous), previous)).isTrue();
    }

    @Test
    void theEarlierSpellingExcusesNoOtherField() {
        var previous = repeat((byte) 0x42, 32);
        var other = UUID.fromString("55555555-5555-5555-5555-555555555555");
        List<Consumer<AuditLogEntity>> changes = List.of(
                row -> row.setId(other),
                row -> row.setOrganizationId(other),
                row -> row.setActorId(null),
                row -> row.setAction("QUERY_REJECTED"),
                row -> row.setResourceType("user"),
                row -> row.setResourceId(other),
                row -> row.setMetadata("{\"foo\":\"baz\"}"),
                row -> row.setUserAgent("someone-else/1"),
                row -> row.setCreatedAt(Instant.parse("2026-01-01T00:00:01Z")));

        for (int i = 0; i < changes.size(); i++) {
            var row = rowHashedOver("0:0:0:0:0:0:0:1", "::1", previous);
            changes.get(i).accept(row);

            assertThat(hasherA.verifies(row, previous)).as("change %d", i).isFalse();
        }
    }

    @Test
    void theEarlierSpellingIsHeldToItsKeyAndItsPlaceInTheChain() {
        var previous = repeat((byte) 0x42, 32);
        var chained = rowHashedOver("0:0:0:0:0:0:0:1", "::1", previous);
        var anchor = rowHashedOver("0:0:0:0:0:0:0:1", "::1", null);

        assertThat(hasherA.verifies(chained, previous)).isTrue();
        assertThat(hasherA.verifies(chained, repeat((byte) 0x43, 32))).isFalse();
        assertThat(hasherA.verifies(chained, null)).isFalse();
        assertThat(hasherB.verifies(chained, previous)).isFalse();
        assertThat(hasherA.verifies(anchor, null)).isTrue();
        assertThat(hasherA.verifies(anchor, previous)).isFalse();
    }

    // inet holds a netmask as well, and the address is read without it. A row that has one is not
    // the row that was hashed, whatever its hash says.
    @ParameterizedTest
    @CsvSource({
            "10.0.0.1, 8", "10.0.0.1, 31", "10.0.0.1, 0", "10.0.0.1, 128",
            "2001:db8::1, 64", "2001:db8::1, 127", "2001:db8::1, 32", "2001:db8::1, 0",
            "::ffff:10.0.0.1, 96", "::ffff:10.0.0.1, 32", "1:2:3:4:5:6:7:8, 64"})
    void aRowWhoseAddressCarriesANetmaskDoesNotVerify(String address, int maskLength) {
        var previous = repeat((byte) 0x42, 32);
        var row = rowHashedOver(address, address, previous);
        assertThat(hasherA.verifies(row, previous)).isTrue();

        row.setIpMaskLength(maskLength);

        assertThat(hasherA.verifies(row, previous)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"10.0.0.1, 32", "0.0.0.0, 32", "2001:db8::1, 128", "::, 128", "::ffff:10.0.0.1, 128",
            "1:2:3:4:5:6:7:8, 128"})
    void aHostAddressReadWithItsFullMaskLengthVerifies(String address, int maskLength) {
        var row = rowHashedOver(address, address, null);
        row.setIpMaskLength(maskLength);

        assertThat(hasherA.verifies(row, null)).isTrue();
    }

    @Test
    void theEarlierSpellingDoesNotExcuseANetmask() {
        var row = rowHashedOver("2001:db8:0:0:0:0:0:1", "2001:db8::1", null);
        row.setIpMaskLength(128);
        assertThat(hasherA.verifies(row, null)).isTrue();

        row.setIpMaskLength(64);

        assertThat(hasherA.verifies(row, null)).isFalse();
    }

    // A mask length with no address cannot come from the column; it is not taken for a host.
    @Test
    void aMaskLengthWithoutAnAddressDoesNotVerify() {
        var row = rowHashedOver(null, null, null);
        assertThat(hasherA.verifies(row, null)).isTrue();

        row.setIpMaskLength(32);

        assertThat(hasherA.verifies(row, null)).isFalse();
    }

    /** A row hashed over {@code hashedOver} as the request carried it, read back with {@code readBack}. */
    private AuditLogEntity rowHashedOver(String hashedOver, String readBack, byte[] previousHash) {
        var row = baseRow();
        row.setIpAddress(hashedOver);
        row.setPreviousHash(previousHash);
        row.setCurrentHash(hasherA.hash(row, previousHash));
        row.setIpAddress(readBack);
        return row;
    }

    private static byte[] repeat(byte value, int length) {
        var bytes = new byte[length];
        java.util.Arrays.fill(bytes, value);
        return bytes;
    }

    private static AuditLogEntity baseRow() {
        var row = new AuditLogEntity();
        row.setId(UUID.fromString("11111111-1111-1111-1111-111111111111"));
        row.setOrganizationId(UUID.fromString("22222222-2222-2222-2222-222222222222"));
        row.setActorId(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        row.setAction("QUERY_SUBMITTED");
        row.setResourceType("query_request");
        row.setResourceId(UUID.fromString("44444444-4444-4444-4444-444444444444"));
        row.setMetadata("{\"foo\":\"bar\"}");
        row.setIpAddress("10.0.0.1");
        row.setUserAgent("Mozilla/5.0");
        row.setCreatedAt(Instant.parse("2026-01-01T00:00:00Z"));
        return row;
    }
}
