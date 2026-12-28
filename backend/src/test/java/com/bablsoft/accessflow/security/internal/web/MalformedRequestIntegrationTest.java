package com.bablsoft.accessflow.security.internal.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.bablsoft.accessflow.CapturedLogs;
import com.bablsoft.accessflow.TestcontainersConfig;
import com.bablsoft.accessflow.core.api.AuthProviderType;
import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.core.internal.persistence.entity.OrganizationEntity;
import com.bablsoft.accessflow.core.internal.persistence.entity.UserEntity;
import com.bablsoft.accessflow.core.internal.persistence.repo.OrganizationRepository;
import com.bablsoft.accessflow.core.internal.persistence.repo.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * What a request gets that the framework cannot take as it came, on a real Tomcat and without an
 * account: a body that is no JSON, a parameter that cannot be decoded, a method, a content type or
 * an answer format the endpoint does not have. Each is the client's error and is answered as one.
 * None is the catch-all's 500, and none puts what the client sent into the log, where the parser's
 * own message would carry it, line breaks included.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportTestcontainers(TestcontainersConfig.class)
class MalformedRequestIntegrationTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String PASSWORD = "Password123!";
    private static final String LOGIN = "/api/v1/auth/login";
    private static final String JSON = "application/json";
    private static final int ANSWER_TIMEOUT_MILLIS = 30_000;
    // Other threads log while a request is in flight; these are the loggers that speak of a request.
    private static final List<String> REQUEST_LOGGERS = List.of("com.bablsoft.accessflow.security",
            "com.bablsoft.accessflow.notifications", "org.springframework.web", "org.springframework.security",
            "org.apache.catalina", "org.apache.coyote", "org.apache.tomcat");
    private static final String FORM = "application/x-www-form-urlencoded";

    @LocalServerPort int port;
    @Autowired OrganizationRepository organizationRepository;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JdbcTemplate jdbcTemplate;

    // The JSON parser quotes a value it cannot convert, and the escape arrives in its message as
    // the line break it stands for: left in an ERROR line, a line of the client's own in the log.
    @Test
    void aBodyWithAValueOfTheWrongKindIsA400ThatQuotesNothing() throws IOException {
        var exchange = send("POST", "/api/v1/auth/setup", Map.of("Content-Type", JSON),
                "{\"organization_name\":\"x\",\"email\":\"a@b.c\",\"password\":\"Password123!\","
                        + "\"governs_apis\":\"x\\nforged-line-marker\"}");

        assertClientError(exchange, 400, "VALIDATION_ERROR", "forged-line-marker");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"email\":\"cut-zq-marker", "{\"email\":{\"zq-marker\":1},\"password\":\"x\"}",
        "zq-marker"})
    void aBodyThatCannotBeReadIsA400(String body) throws IOException {
        var exchange = send("POST", LOGIN, Map.of("Content-Type", JSON), body);

        assertClientError(exchange, 400, "VALIDATION_ERROR", "zq-marker");
    }

    // Spring parses a multipart body before it looks for a controller, on any path. A part whose
    // filename names a charset is asked for that charset, and the JDK's exception is the name:
    // one with a line feed in it was a line of the client's own under the catch-all's ERROR.
    @Test
    void aMultipartBodyThatCannotBeParsedIsA400ThatQuotesNothing() throws IOException {
        var part = "--b\r\nContent-Disposition: form-data; name=\"f\"; filename*=x\nforged-line-marker''y\r\n\r\nz\r\n";
        var whole = send("POST", LOGIN, Map.of("Content-Type", "multipart/form-data; boundary=b"), part + "--b--\r\n");
        var cutShort = send("POST", LOGIN, Map.of("Content-Type", "multipart/form-data; boundary=b"),
                "--b\r\nContent-Disposition: form-data; name=\"f\"\r\n\r\ncut-zq-marker");

        assertClientError(whole, 400, "VALIDATION_ERROR", "forged-line-marker");
        assertClientError(cutShort, 400, "VALIDATION_ERROR", "cut-zq-marker");
    }

    // Tomcat quotes a parameter it cannot decode, and refuses more parameters than it allows in
    // the same way. The actuator reads the parameters of every request it serves, and its health
    // endpoint is open.
    @Test
    void parametersTomcatCannotReadAreRefused() throws IOException {
        var undecodable = send("GET", "/actuator/health?zq-marker=%zz", Map.of(), null);
        var tooMany = send("GET", "/actuator/health?" + "p=1&".repeat(1001) + "q=1", Map.of(), null);

        assertClientError(undecodable, 400, "REQUEST_REJECTED", "%zz");
        assertClientError(tooMany, 400, "REQUEST_REJECTED");
    }

    // A form body is read as parameters, and one that is no form is quoted whole, line breaks and all.
    @Test
    void aFormBodyThatIsNoFormIsRefused() throws IOException {
        var exchange = send("POST", "/api/v1/integrations/slack/commands", Map.of("Content-Type", FORM),
                "=x\r\nforged-line-marker");

        assertClientError(exchange, 400, "REQUEST_REJECTED", "forged-line-marker");
    }

    // With a query string on the request Spring hands the controller the body as it was sent,
    // and the callback decodes it itself: a body that is no form is no callback of Slack's, and is
    // answered like one with a bad signature, which has no body.
    @Test
    void aSlackCallbackWhoseBodyIsNoFormIsAnsweredLikeABadSignature() throws IOException {
        var exchange = send("POST", "/api/v1/integrations/slack/commands?x=1", Map.of("Content-Type", FORM),
                "a=%\nzq-marker&b=1");

        assertThat(exchange.status()).as(exchange.body()).isEqualTo(401);
        assertNothingLogged(exchange, "zq-marker");
    }

    // Spring has a filter that reads a form body sent with PUT, PATCH or DELETE, ahead of the
    // security filters; left on, a body it could not decode was thrown from there, quoted in an
    // ERROR line of the container's and answered 401. It is off: the body is never read.
    @Test
    void aFormBodySentWithPutIsNotReadAheadOfTheSecurityFilters() throws IOException {
        var exchange = send("PUT", LOGIN, Map.of("Content-Type", FORM), "a=%\nzq-marker&b=1");

        assertClientError(exchange, 405, "METHOD_NOT_ALLOWED", "zq-marker");
    }

    @Test
    void aMethodTheEndpointDoesNotHaveIsA405ThatNamesTheOnesItHas() throws IOException {
        var exchange = send("DELETE", LOGIN, Map.of(), null);

        assertClientError(exchange, 405, "METHOD_NOT_ALLOWED");
        assertThat(exchange.head()).containsIgnoringCase("Allow: POST");
    }

    @Test
    void aContentTypeTheEndpointDoesNotTakeIsA415() throws IOException {
        var exchange = send("POST", LOGIN, Map.of("Content-Type", "text/zq-marker"), "zq-marker");

        assertClientError(exchange, 415, "UNSUPPORTED_MEDIA_TYPE", "zq-marker");
    }

    // Spring MVC learns that it cannot write the answer in a form the client accepts only once
    // the controller has returned, so this 406 comes after the sign-in has happened. That is not
    // changed here and is pinned so that it is not taken for more: the answer is the client's
    // error and not a 500, and the row says what was done.
    @Test
    void anAnswerFormatTheEndpointCannotWriteIsA406AfterTheRequestWasCarriedOut() throws IOException {
        var user = saveUser();

        var exchange = send("POST", LOGIN, Map.of("Content-Type", JSON, "Accept", "text/plain"),
                "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(user.getEmail(), PASSWORD));

        assertClientError(exchange, 406, "NOT_ACCEPTABLE");
        assertThat(jdbcTemplate.queryForList("SELECT action FROM audit_log WHERE organization_id = ?",
                String.class, user.getOrganization().getId())).containsExactly("USER_LOGIN");
    }

    // Every part is reported, not only the first to fail: the status says nothing about the log.
    // The trace id is what ties the answer to the request's log lines, as on every other error.
    private static void assertClientError(Exchange exchange, int status, String error) {
        assertSoftly(softly -> {
            softly.assertThat(exchange.status()).as(exchange.body()).isEqualTo(status);
            softly.assertThat(exchange.head()).as("the answer's head")
                    .containsIgnoringCase("Content-Type: application/problem+json");
            softly.assertThat(exchange.body()).as("the answer")
                    .contains("\"error\":\"" + error + "\"").contains("\"traceId\":\"");
            softly.assertThat(exchange.events()).as("lines at WARN or above about the request")
                    .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)
                            && REQUEST_LOGGERS.stream().anyMatch(event.getLoggerName()::startsWith));
        });
    }

    private static void assertClientError(Exchange exchange, int status, String error, String marker) {
        assertClientError(exchange, status, error);
        assertThat(exchange.body()).as("the answer").doesNotContain(marker);
        assertNothingLogged(exchange, marker);
    }

    // At the suite's level, INFO and above: DEBUG is the framework's to fill with what it was sent.
    private static void assertNothingLogged(Exchange exchange, String marker) {
        assertThat(exchange.logged()).as("the log").doesNotContain(marker);
        assertThat(exchange.events()).as("lines at WARN or above about the request")
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)
                        && REQUEST_LOGGERS.stream().anyMatch(event.getLoggerName()::startsWith));
    }

    private UserEntity saveUser() {
        var org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName("Malformed request " + org.getId());
        org.setSlug("malformed-request-" + org.getId());
        organizationRepository.save(org);
        var user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail("malformed-request-" + user.getId() + "@example.com");
        user.setDisplayName("Malformed Request");
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        user.setRole(UserRoleType.ANALYST);
        user.setAuthProvider(AuthProviderType.LOCAL);
        user.setActive(true);
        user.setOrganization(org);
        return userRepository.save(user);
    }

    /** One answer, and what the application logged while giving it. */
    private record Exchange(int status, String head, String body, String logged, List<ILoggingEvent> events) {
    }

    /**
     * One HTTP/1.0 request, so the answer is not chunked and the server closes the connection; one
     * that never did fails the test after the timeout, where it would otherwise hang the suite.
     */
    private Exchange send(String method, String pathAndQuery, Map<String, String> headers, String content)
            throws IOException {
        var body = content == null ? new byte[0] : content.getBytes(StandardCharsets.ISO_8859_1);
        var head = new StringBuilder(method).append(' ').append(pathAndQuery).append(" HTTP/1.0\r\n")
                .append("Host: ").append(LOOPBACK).append(':').append(port).append("\r\n");
        if (content != null) {
            head.append("Content-Length: ").append(body.length).append("\r\n");
        }
        headers.forEach((name, value) -> head.append(name).append(": ").append(value).append("\r\n"));
        head.append("\r\n");
        try (var logs = CapturedLogs.start(); var socket = new Socket(LOOPBACK, port)) {
            socket.setSoTimeout(ANSWER_TIMEOUT_MILLIS);
            socket.getOutputStream().write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().write(body);
            socket.getOutputStream().flush();
            var answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int blankLine = answer.indexOf("\r\n\r\n");
            assertThat(blankLine).as(answer).isPositive();
            return new Exchange(Integer.parseInt(answer.substring(9, 12)), answer.substring(0, blankLine),
                    answer.substring(blankLine + 4), logs.text(), logs.events());
        }
    }
}
