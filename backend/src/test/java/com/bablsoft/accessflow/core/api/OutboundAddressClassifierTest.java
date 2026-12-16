package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Set;

import static com.bablsoft.accessflow.core.api.OutboundAddressCategory.CGNAT;
import static com.bablsoft.accessflow.core.api.OutboundAddressCategory.LINK_LOCAL;
import static com.bablsoft.accessflow.core.api.OutboundAddressCategory.LOOPBACK;
import static com.bablsoft.accessflow.core.api.OutboundAddressCategory.METADATA;
import static com.bablsoft.accessflow.core.api.OutboundAddressCategory.PRIVATE;
import static com.bablsoft.accessflow.core.api.OutboundAddressCategory.UNSPECIFIED;
import static org.assertj.core.api.Assertions.assertThat;

class OutboundAddressClassifierTest {

    private static Set<OutboundAddressCategory> classify(String literal) throws UnknownHostException {
        return OutboundAddressClassifier.classify(InetAddress.getByName(literal));
    }

    @ParameterizedTest
    @CsvSource({
            "127.0.0.1, LOOPBACK", "127.8.9.10, LOOPBACK", "::1, LOOPBACK",
            "0.0.0.0, UNSPECIFIED", "0.1.2.3, UNSPECIFIED", "::, UNSPECIFIED",
            "169.254.10.1, LINK_LOCAL", "fe80::1, LINK_LOCAL", "febf::1, LINK_LOCAL",
            "10.1.2.3, PRIVATE", "172.16.0.1, PRIVATE", "172.31.255.255, PRIVATE",
            "192.168.1.1, PRIVATE", "fc00::1, PRIVATE", "fd12:3456::1, PRIVATE", "fec0::1, PRIVATE",
            "100.64.0.1, CGNAT", "100.127.255.254, CGNAT",
            "224.0.0.1, MULTICAST", "239.255.255.255, MULTICAST", "ff02::1, MULTICAST",
            "192.0.0.8, RESERVED", "192.0.2.1, RESERVED", "192.88.99.1, RESERVED",
            "198.18.0.1, RESERVED", "198.19.255.255, RESERVED", "198.51.100.7, RESERVED",
            "203.0.113.9, RESERVED", "240.0.0.1, RESERVED", "255.255.255.255, RESERVED",
            "64:ff9b:1::808:808, RESERVED"})
    void anAddressFallsIntoItsCategory(String literal, OutboundAddressCategory expected)
            throws UnknownHostException {
        assertThat(classify(literal)).containsExactly(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "1.1.1.1", "100.63.255.255", "100.128.0.1", "172.15.0.1",
            "172.32.0.1", "192.169.0.1", "192.0.1.1", "198.17.0.1", "198.20.0.1", "169.253.0.1",
            "2001:4860:4860::8888", "2002:808:808::1", "64:ff9b::808:808", "fe00::1"})
    void aPublicAddressHasNoCategory(String literal) throws UnknownHostException {
        assertThat(classify(literal)).isEmpty();
    }

    @Test
    void metadataEndpointsAreRecognised() throws UnknownHostException {
        assertThat(classify("169.254.169.254")).containsExactlyInAnyOrder(METADATA, LINK_LOCAL);
        assertThat(classify("100.100.100.200")).containsExactlyInAnyOrder(METADATA, CGNAT);
        assertThat(classify("fd00:ec2::254")).containsExactlyInAnyOrder(METADATA, PRIVATE);
        assertThat(classify("fd20:ce::254")).containsExactlyInAnyOrder(METADATA, PRIVATE);
    }

    @Test
    void neighboursOfTheMetadataEndpointsAreNotMetadata() throws UnknownHostException {
        assertThat(classify("169.254.169.253")).containsExactly(LINK_LOCAL);
        assertThat(classify("100.100.100.201")).containsExactly(CGNAT);
        assertThat(classify("fd20:ce::253")).containsExactly(PRIVATE);
        assertThat(classify("fd00:ec2:1::254")).containsExactly(PRIVATE);
        assertThat(classify("fd00:ec3::254")).containsExactly(PRIVATE);
    }

    @ParameterizedTest
    @CsvSource({
            "::127.0.0.1, LOOPBACK", "64:ff9b::7f00:1, LOOPBACK", "2002:7f00:1::, LOOPBACK",
            "::a00:1, PRIVATE", "64:ff9b::a00:1, PRIVATE", "2002:a00:1::1, PRIVATE",
            "::0.0.0.2, UNSPECIFIED", "2002:a9fe:0a01::, LINK_LOCAL"})
    void anIpv6AddressCarryingIpv4TakesTheCarriedCategory(String literal,
                                                          OutboundAddressCategory expected)
            throws UnknownHostException {
        assertThat(classify(literal)).containsExactly(expected);
    }

    @Test
    void aCarriedMetadataAddressIsMetadata() throws UnknownHostException {
        assertThat(classify("2002:a9fe:a9fe::")).contains(METADATA);
        assertThat(classify("64:ff9b::a9fe:a9fe")).contains(METADATA);
    }

    @Test
    void anIpv4MappedAddressIsUnwrappedFromRawBytes() {
        var mapped = new byte[16];
        mapped[10] = (byte) 0xff;
        mapped[11] = (byte) 0xff;
        mapped[12] = 10;
        mapped[15] = 1;

        assertThat(OutboundAddressClassifier.classify(mapped)).containsExactly(PRIVATE);
        assertThat(OutboundAddressClassifier.classify(new byte[] {10, 0, 0, 1})).containsExactly(PRIVATE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "LOCALHOST", "api.localhost", "localhost.", " Localhost "})
    void localhostNamesAreLoopback(String host) {
        assertThat(OutboundAddressClassifier.classifyHostName(host)).containsExactly(LOOPBACK);
    }

    @Test
    void theGcpMetadataNameIsMetadata() {
        assertThat(OutboundAddressClassifier.classifyHostName("metadata.google.internal"))
                .containsExactly(METADATA);
        assertThat(OutboundAddressClassifier.classifyHostName("Metadata.Google.Internal."))
                .containsExactly(METADATA);
    }

    @ParameterizedTest
    @ValueSource(strings = {"example.com", "notlocalhost", "localhost.example.com",
            "metadata.google.internal.example.com", ""})
    void otherNamesHaveNoCategory(String host) {
        assertThat(OutboundAddressClassifier.classifyHostName(host)).isEmpty();
    }

    @Test
    void normalizeHostStripsBracketsCaseAndOneTrailingDot() {
        assertThat(OutboundAddressClassifier.normalizeHost("[::1]")).isEqualTo("::1");
        assertThat(OutboundAddressClassifier.normalizeHost("API.Example.COM.")).isEqualTo("api.example.com");
        assertThat(OutboundAddressClassifier.normalizeHost(null)).isEmpty();
        assertThat(OutboundAddressClassifier.normalizeHost("[half")).isEqualTo("[half");
    }

    @Test
    void unspecifiedCategoryIsDistinctFromLoopback() throws UnknownHostException {
        assertThat(classify("::")).doesNotContain(LOOPBACK).contains(UNSPECIFIED);
    }

    @Test
    void aRawAddressOfAnotherLengthIsRejected() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> OutboundAddressClassifier.classify(new byte[5]))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
