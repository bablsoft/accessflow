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
    void equalityIsByValue() {
        var a = CidrBlock.parse("10.0.0.0/8").orElseThrow();
        var b = CidrBlock.parse("10.0.0.0/8").orElseThrow();
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(CidrBlock.parse("10.0.0.0/9").orElseThrow());
        assertThat(a.toString()).contains("/8");
    }
}
