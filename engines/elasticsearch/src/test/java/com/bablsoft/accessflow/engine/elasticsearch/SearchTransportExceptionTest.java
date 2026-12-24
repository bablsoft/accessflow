package com.bablsoft.accessflow.engine.elasticsearch;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLHandshakeException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;

import static org.assertj.core.api.Assertions.assertThat;

class SearchTransportExceptionTest {

    private static final String HOST = "search.corp.internal";

    private static String messageOf(Exception cause) {
        return SearchTransportException.withoutResponse(cause).getMessage();
    }

    private static <T extends Throwable> T causedBy(T failure, Throwable cause) {
        failure.initCause(cause);
        return failure;
    }

    @Test
    void namesARefusedConnectionWithoutTheHostTheDriverQuotes() {
        assertThat(messageOf(new ConnectException("Connect to https://" + HOST + ":9200 [" + HOST
                + "/10.1.2.3] failed: Connection refused")))
                .isEqualTo("Search transport error: ConnectException: Connection refused");
    }

    @Test
    void namesTheTlsFailureAndNotTheCertificateErrorBelowIt() {
        var tls = causedBy(new SSLHandshakeException("No name matching " + HOST + " found"),
                new CertificateException("No name matching " + HOST + " found"));
        assertThat(messageOf(new IOException(tls.getMessage(), tls)))
                .isEqualTo("Search transport error: SSLHandshakeException");
    }

    @Test
    void namesAnUnknownHostWithoutTheHost() {
        assertThat(messageOf(new IOException(HOST, new UnknownHostException(HOST))))
                .isEqualTo("Search transport error: UnknownHostException");
    }

    @Test
    void namesTheInnermostCauseWhenNoneIsTelling() {
        assertThat(messageOf(new IOException("Connection reset",
                new SocketException("Connection reset"))))
                .isEqualTo("Search transport error: SocketException: Connection reset");
        assertThat(messageOf(new NoRouteToHostException("No route to host")))
                .isEqualTo("Search transport error: NoRouteToHostException: No route to host");
        assertThat(messageOf(new IOException(HOST + " went away")))
                .isEqualTo("Search transport error: IOException");
    }

    @Test
    void readsBothConnectAndSocketTimeoutsAsTimeouts() {
        var read = SearchTransportException.withoutResponse(new SocketTimeoutException("30 s"));
        var elasticConnect = SearchTransportException.withoutResponse(
                new ConnectException("Timeout connecting to [" + HOST + "/10.1.2.3:9200]"));
        assertThat(read.timeout()).isTrue();
        assertThat(elasticConnect.timeout()).isTrue();
        assertThat(elasticConnect).hasMessage("Search request timed out");
    }

    @Test
    void toleratesACauseWithNoMessageAndNoCauseAtAll() {
        assertThat(messageOf(new ConnectException()))
                .isEqualTo("Search transport error: ConnectException");
        assertThat(new SearchTransportException(0, null, false, null))
                .hasMessage("Search transport error");
    }

    @Test
    void stopsOnACyclicCauseChain() {
        var outer = new IOException("outer");
        outer.initCause(new IOException("inner", outer));
        assertThat(messageOf(outer)).isEqualTo("Search transport error: IOException");
    }
}
