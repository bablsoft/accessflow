package com.bablsoft.accessflow.core.api;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class OutboundTargetGuardTest {

    private final OutboundTargetGuard allowsEveryHost = host -> Optional.empty();

    @Test
    void refusesANonHttpScheme() {
        assertThat(allowsEveryHost.check(URI.create("ftp://svc.example.com/x")))
                .contains(OutboundTargetRejection.SCHEME_NOT_ALLOWED);
        assertThat(allowsEveryHost.check(URI.create("/relative")))
                .contains(OutboundTargetRejection.SCHEME_NOT_ALLOWED);
    }

    @Test
    void refusesUserInfo() {
        assertThat(allowsEveryHost.check(URI.create("https://user:pw@svc.example.com/x")))
                .contains(OutboundTargetRejection.USERINFO_PRESENT);
    }

    @Test
    void refusesAMissingHost() {
        assertThat(allowsEveryHost.check(URI.create("http:///x")))
                .contains(OutboundTargetRejection.HOST_MISSING);
    }

    @Test
    void delegatesTheHostOfAnHttpUrl() {
        OutboundTargetGuard refusesSvc = host -> host.equals("svc.example.com")
                ? Optional.of(OutboundTargetRejection.RESTRICTED_ADDRESS) : Optional.empty();

        assertThat(refusesSvc.check(URI.create("HTTPS://svc.example.com/x")))
                .contains(OutboundTargetRejection.RESTRICTED_ADDRESS);
        assertThat(refusesSvc.check(URI.create("http://other.example.com/x"))).isEmpty();
    }

    @Test
    void rejectionCodeIsLowerCase() {
        assertThat(OutboundTargetRejection.METADATA_ENDPOINT.code()).isEqualTo("metadata_endpoint");
    }
}
