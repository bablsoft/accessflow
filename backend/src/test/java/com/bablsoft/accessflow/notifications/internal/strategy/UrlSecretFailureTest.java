package com.bablsoft.accessflow.notifications.internal.strategy;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.io.IOException;
import java.net.ConnectException;

import static org.assertj.core.api.Assertions.assertThat;

class UrlSecretFailureTest {

    private static final String URL = "https://api.telegram.org/bot123:abc/sendMessage";

    @Test
    void namesTheFailureByClassAndNeverByMessageOrCause() {
        var failure = new ResourceAccessException("I/O error on POST request for \"" + URL + "\"",
                new ConnectException("Connect to " + URL + " failed"));

        var ex = UrlSecretFailure.of("Telegram delivery failed", failure);

        assertThat(ex).hasMessage(
                "Telegram delivery failed (ResourceAccessException <- ConnectException)");
        assertThat(ex.getCause()).isNull();
    }

    @Test
    void describesASingleException() {
        assertThat(UrlSecretFailure.describe(new IOException(URL))).isEqualTo("IOException");
    }

    @Test
    void stopsDescribingADeepChain() {
        Throwable chain = new IllegalStateException("0");
        for (int i = 1; i < 10; i++) {
            chain = new IllegalStateException(String.valueOf(i), chain);
        }

        assertThat(UrlSecretFailure.describe(chain).split(" <- ")).hasSize(5);
    }
}
