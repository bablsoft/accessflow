package com.bablsoft.accessflow.netzone.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CidrBlockTest {

    @Test
    void ipv4BlockContainsOnlyItsRange() {
        var block = CidrBlock.parse("172.20.0.0/16").orElseThrow();
        assertThat(block.contains(CidrBlock.toBytes("172.20.0.1"))).isTrue();
        assertThat(block.contains(CidrBlock.toBytes("172.20.255.254"))).isTrue();
        assertThat(block.contains(CidrBlock.toBytes("172.30.0.1"))).isFalse();
        assertThat(block.contains(CidrBlock.toBytes("::1"))).isFalse();
        assertThat(block.contains(null)).isFalse();
    }

    @Test
    void bareAddressIsASingleHost() {
        var block = CidrBlock.parse("10.0.0.5").orElseThrow();
        assertThat(block.prefixLength()).isEqualTo(32);
        assertThat(block.contains(CidrBlock.toBytes("10.0.0.5"))).isTrue();
        assertThat(block.contains(CidrBlock.toBytes("10.0.0.6"))).isFalse();
    }

    @Test
    void ipv6AndZeroPrefixAreSupported() {
        assertThat(CidrBlock.parse("fd00::/8").orElseThrow().contains(CidrBlock.toBytes("fd12::1"))).isTrue();
        assertThat(CidrBlock.parse("0.0.0.0/0").orElseThrow().contains(CidrBlock.toBytes("8.8.8.8"))).isTrue();
        assertThat(CidrBlock.parse("10.0.0.0/12").orElseThrow().contains(CidrBlock.toBytes("10.15.0.1"))).isTrue();
        assertThat(CidrBlock.parse("10.0.0.0/12").orElseThrow().contains(CidrBlock.toBytes("10.16.0.1"))).isFalse();
    }

    @Test
    void rejectsMalformedInputWithoutResolvingNames() {
        assertThat(CidrBlock.parse(null)).isEmpty();
        assertThat(CidrBlock.parse(" ")).isEmpty();
        assertThat(CidrBlock.parse("example.com/24")).isEmpty();
        assertThat(CidrBlock.parse("10.0.0.0/33")).isEmpty();
        assertThat(CidrBlock.parse("10.0.0.0/-1")).isEmpty();
        assertThat(CidrBlock.parse("10.0.0.0/x")).isEmpty();
        assertThat(CidrBlock.parse("abc")).isEmpty();
        assertThat(CidrBlock.parse("999.1.1.1/8")).isEmpty();
        assertThat(CidrBlock.toBytes(null)).isNull();
        assertThat(CidrBlock.toBytes("")).isNull();
    }

    @Test
    void acceptsOnlyStrictNumericLiterals() {
        assertThat(CidrBlock.parse("bad.de")).isEmpty();
        assertThat(CidrBlock.parse("cafe.ee/16")).isEmpty();
        assertThat(CidrBlock.parse("10.0.0")).isEmpty();
        assertThat(CidrBlock.parse("1.2")).isEmpty();
        assertThat(CidrBlock.parse("10.0.0.01")).isEmpty();
        assertThat(CidrBlock.parse("10.0.0.0/")).isEmpty();
        assertThat(CidrBlock.parse("10.0.0.0/0008")).isEmpty();
        assertThat(CidrBlock.parse("fd00:::1")).isEmpty();
        assertThat(CidrBlock.parse("1::2::3")).isEmpty();
        assertThat(CidrBlock.parse("1:2:3:4:5:6:7:8:9")).isEmpty();
        assertThat(CidrBlock.parse("fd00::g")).isEmpty();
        assertThat(CidrBlock.parse("::ffff:10.0.0")).isEmpty();
        assertThat(CidrBlock.parse("1:2:3:4:5:6:7:8").orElseThrow().prefixLength()).isEqualTo(128);
        assertThat(CidrBlock.parse("::").orElseThrow().prefixLength()).isEqualTo(128);
    }

    @Test
    void edgeCasesOfTheLiteralGrammar() {
        assertThat(CidrBlock.parse("1::").orElseThrow().network())
                .isEqualTo(new byte[] {0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        assertThat(CidrBlock.parse("10.0.0.0/+8")).as("a signed prefix").isEmpty();
        assertThat(CidrBlock.parse("10.0.0.256")).as("an octet over 255").isEmpty();
        assertThat(CidrBlock.parse("fd00::/129")).as("an IPv6 prefix over 128").isEmpty();
        assertThat(CidrBlock.parse("1:2:3:4:5:6:7:")).as("a trailing colon").isEmpty();
        assertThat(CidrBlock.parse("1:2:3:4:5:6:7:8::")).as("eight groups plus ::").isEmpty();
        assertThat(CidrBlock.parse("::1:2:3:4:5:6:7:8")).as(":: plus eight groups").isEmpty();
        assertThat(CidrBlock.parse("10.0.0.0/008")).as("a zero-padded prefix").isEmpty();
        assertThat(CidrBlock.parse("10.0.0.0/08")).as("a zero-padded prefix").isEmpty();
        assertThat(CidrBlock.parse("0.0.0.0/0").orElseThrow().prefixLength()).isZero();
        assertThat(CidrBlock.parse("10.0.0.0/8").orElseThrow().prefixLength()).isEqualTo(8);
    }

    @Test
    void rejectsHostBitsBelowThePrefix() {
        assertThat(CidrBlock.parse("10.1.2.3/8")).isEmpty();
        assertThat(CidrBlock.parse("172.20.0.1/16")).isEmpty();
        assertThat(CidrBlock.parse("fd00::1/8")).isEmpty();
        assertThat(CidrBlock.parse("10.1.2.3/32")).isPresent();
    }

    @Test
    void ipv4MappedIpv6IsReadAsIpv4() {
        assertThat(CidrBlock.toBytes("::ffff:10.0.0.1")).containsExactly(10, 0, 0, 1);
        assertThat(CidrBlock.toBytes("::FFFF:0a00:0001")).containsExactly(10, 0, 0, 1);
        var block = CidrBlock.parse("10.0.0.0/8").orElseThrow();
        assertThat(block.contains(CidrBlock.toBytes("::ffff:10.9.8.7"))).isTrue();
        assertThat(CidrBlock.toBytes("64:ff9b::10.0.0.1")).hasSize(16);
    }

    @Test
    void equalityIsByValue() {
        var a = CidrBlock.parse("10.0.0.0/8").orElseThrow();
        var b = CidrBlock.parse("10.0.0.0/8").orElseThrow();
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(CidrBlock.parse("10.0.0.0/9").orElseThrow());
        assertThat(a.toString()).contains("/8");
    }
}
