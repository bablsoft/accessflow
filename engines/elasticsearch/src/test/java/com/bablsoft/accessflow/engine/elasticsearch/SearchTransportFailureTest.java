package com.bablsoft.accessflow.engine.elasticsearch;

import com.bablsoft.accessflow.core.api.DatasourceConnectionDescriptor;
import com.bablsoft.accessflow.core.api.DatasourceConnectionTestException;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.QueryExecutionFailedException;
import com.bablsoft.accessflow.core.api.SslMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Drives both REST clients against real sockets, because what each driver raises for a refused
 * port, a TLS mismatch or an unknown host is exactly what the host has to tell apart.
 */
class SearchTransportFailureTest {

    private static final String SECRET = "s3cret-value";

    private static SearchTransportFactory factory(TransportFlavor flavor) {
        return new SearchTransportFactory(ciphertext -> SECRET,
                ElasticsearchEngineSettings.from(Map.of("socket-timeout", "PT0.3S")), flavor);
    }

    private static DatasourceConnectionDescriptor descriptor(String host, int port,
                                                             SslMode sslMode) {
        return new DatasourceConnectionDescriptor(UUID.randomUUID(), UUID.randomUUID(),
                DbType.ELASTICSEARCH, host, port, null, "elastic", "ENC", sslMode, 10, 1000, false,
                null, false, null, "elasticsearch", null, null, null, null, true, null, null);
    }

    /** The text the connection test hands to the host, which introspection must match. */
    private static String failureText(TransportFlavor flavor, String host, int port,
                                      SslMode sslMode) {
        var target = descriptor(host, port, sslMode);
        var tested = catchThrowableOfType(DatasourceConnectionTestException.class,
                () -> new EsConnectionProbe(factory(flavor)).test(target));
        assertThatThrownBy(() -> new EsSchemaIntrospector(factory(flavor)).introspect(target))
                .isInstanceOf(DatasourceConnectionTestException.class)
                .hasMessage(tested.getMessage());
        assertThat(tested.getMessage()).doesNotContain(host, String.valueOf(port), "127.0.0.1",
                SECRET, "elastic");
        return tested.getMessage();
    }

    private static int closedPort() throws IOException {
        try (var socket = localServer()) {
            return socket.getLocalPort();
        }
    }

    private static ServerSocket localServer() throws IOException {
        return new ServerSocket(0, 50, InetAddress.getByName("localhost"));
    }

    private interface Reply {
        void to(Socket client) throws IOException;
    }

    private static void serve(ServerSocket server, Reply reply) {
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try (var client = server.accept()) {
                    reply.to(client);
                } catch (IOException e) {
                    // The client hung up, or the test closed the server.
                }
            }
        });
    }

    @ParameterizedTest
    @EnumSource
    void refusedConnection(TransportFlavor flavor) throws IOException {
        var port = closedPort();
        assertThat(failureText(flavor, "localhost", port, SslMode.DISABLE))
                .isEqualTo("Search transport error: ConnectException: Connection refused");
        assertThat(failureText(flavor, "localhost", port, SslMode.REQUIRE))
                .isEqualTo("Search transport error: ConnectException: Connection refused");
    }

    @ParameterizedTest
    @EnumSource
    void rejectedTlsHandshake(TransportFlavor flavor) throws Exception {
        // A TLS server without a certificate can agree on no cipher, so it refuses the handshake.
        var context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        try (var server = context.getServerSocketFactory()
                .createServerSocket(0, 50, InetAddress.getByName("localhost"))) {
            serve(server, client -> client.getInputStream().read());
            assertThat(failureText(flavor, "localhost", server.getLocalPort(), SslMode.REQUIRE))
                    .isEqualTo("Search transport error: SSLHandshakeException");
        }
    }

    @ParameterizedTest
    @EnumSource
    void tlsRequestToAPlainHttpServer(TransportFlavor flavor) throws IOException {
        try (var server = localServer()) {
            serve(server, client -> {
                client.getInputStream().read(new byte[4096]);
                client.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
            });
            assertThat(failureText(flavor, "localhost", server.getLocalPort(), SslMode.REQUIRE))
                    .isEqualTo("Search transport error: SSLException");
        }
    }

    @ParameterizedTest
    @EnumSource
    void plainHttpRequestToATlsServer(TransportFlavor flavor) throws IOException {
        try (var server = localServer()) {
            serve(server, client -> {
                client.getInputStream().read(new byte[4096]);
                // A fatal TLS alert record, which is how a TLS server answers plain text.
                client.getOutputStream().write(new byte[] {0x15, 3, 3, 0, 2, 2, 80});
            });
            assertThat(failureText(flavor, "localhost", server.getLocalPort(), SslMode.DISABLE))
                    .isEqualTo("Search transport error: ProtocolException: the server did not "
                            + "answer in HTTP, it may expect TLS");
        }
    }

    @ParameterizedTest
    @EnumSource
    void unknownHost(TransportFlavor flavor) {
        assertThat(failureText(flavor, "no-such-host.invalid", 9200, SslMode.DISABLE))
                .isEqualTo("Search transport error: UnknownHostException");
    }

    @ParameterizedTest
    @EnumSource
    void timeout(TransportFlavor flavor) throws IOException {
        // Never accepts: the kernel completes the connect and the request gets no answer.
        try (var server = localServer();
             var transport = factory(flavor).create(
                     descriptor("localhost", server.getLocalPort(), SslMode.DISABLE))) {
            var failure = catchThrowableOfType(SearchTransportException.class,
                    () -> transport.perform("GET", "/", Map.of(), null, "application/json"));
            assertThat(failure.timeout()).isTrue();
            assertThat(failure).hasMessage("Search request timed out");
        }
    }

    @ParameterizedTest
    @EnumSource
    void queryFailureDetailNamesNoHost(TransportFlavor flavor) throws IOException {
        var port = closedPort();
        try (var transport = factory(flavor).create(
                descriptor("localhost", port, SslMode.DISABLE))) {
            var failure = catchThrowableOfType(SearchTransportException.class,
                    () -> transport.perform("GET", "/", Map.of(), null, "application/json"));
            var translated = new EsExceptionTranslator(TestMessages.keyEcho())
                    .translate(failure, Duration.ofSeconds(5));
            assertThat(translated).isInstanceOfSatisfying(QueryExecutionFailedException.class,
                    ex -> assertThat(ex.detail()).isEqualTo(
                            "Search transport error: ConnectException: Connection refused"));
        }
    }
}
