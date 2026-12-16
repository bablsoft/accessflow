package com.bablsoft.accessflow.apigov.internal.client;

import com.bablsoft.accessflow.core.api.OutboundTargetRejection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class ApiOutboundTargetsTest {

    private final StaticMessageSource messages = new StaticMessageSource();
    private ApiOutboundTargets targets;

    @BeforeEach
    void setUp() {
        messages.setUseCodeAsDefaultMessage(true);
        messages.addMessage("apigov.outbound.metadata_endpoint", Locale.getDefault(), "metadata refused");
        targets = new ApiOutboundTargets(host -> host.equals("meta.example.com")
                ? Optional.of(OutboundTargetRejection.METADATA_ENDPOINT) : Optional.empty(), messages);
    }

    @Test
    void anAllowedUrlHasNoRefusal() {
        assertThat(targets.refusal(URI.create("https://api.example.com/v1"))).isEmpty();
        assertThat(targets.refusalForHost("api.example.com")).isEmpty();
    }

    @Test
    void aRefusedUrlIsWordedFromTheMessageSource() {
        assertThat(targets.refusal(URI.create("https://meta.example.com/v1"))).contains("metadata refused");
        assertThat(targets.refusalForHost("meta.example.com")).contains("metadata refused");
    }

    @Test
    void aStructuralRejectionUsesItsOwnKey() {
        assertThat(targets.refusal(URI.create("ftp://api.example.com/v1")))
                .contains("apigov.outbound.scheme_not_allowed");
    }
}
