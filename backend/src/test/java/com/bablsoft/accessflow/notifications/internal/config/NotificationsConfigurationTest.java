package com.bablsoft.accessflow.notifications.internal.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationsConfigurationTest {

    @Test
    void theGuardedRestClientDoesNotFollowARedirect() throws Exception {
        var followed = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            exchange.getResponseHeaders().add("Location", "/elsewhere");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.createContext("/elsewhere", exchange -> {
            followed.set(true);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            var client = new NotificationsConfiguration().noRedirectNotificationsRestClient();

            var response = client.post()
                    .uri("http://127.0.0.1:" + server.getAddress().getPort() + "/hook")
                    .body("{}")
                    .retrieve()
                    .toBodilessEntity();

            assertThat(response.getStatusCode().value()).isEqualTo(307);
            assertThat(followed).isFalse();
        } finally {
            server.stop(0);
        }
    }
}
