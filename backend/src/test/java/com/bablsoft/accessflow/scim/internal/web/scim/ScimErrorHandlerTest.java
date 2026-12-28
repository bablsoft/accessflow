package com.bablsoft.accessflow.scim.internal.web.scim;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bablsoft.accessflow.core.api.QuotaExceededException;
import com.bablsoft.accessflow.core.api.QuotaType;
import com.bablsoft.accessflow.scim.internal.protocol.ScimInvalidFilterException;
import com.bablsoft.accessflow.scim.internal.protocol.ScimResourceNotFoundException;
import com.bablsoft.accessflow.scim.internal.protocol.ScimUniquenessException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.web.firewall.RequestRejectedException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ScimErrorHandlerTest {

    private final ScimErrorHandler handler = new ScimErrorHandler();

    @Test
    void protocolExceptionsMapToTheirStatusAndScimType() {
        var notFound = handler.handleProtocol(
                new ScimResourceNotFoundException("User", "abc"));
        assertThat(notFound.getStatusCode().value()).isEqualTo(404);
        assertThat(notFound.getBody().scimType()).isNull();

        var conflict = handler.handleProtocol(new ScimUniquenessException("dup"));
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);
        assertThat(conflict.getBody().scimType()).isEqualTo("uniqueness");

        var badFilter = handler.handleProtocol(new ScimInvalidFilterException("bad"));
        assertThat(badFilter.getStatusCode().value()).isEqualTo(400);
        assertThat(badFilter.getBody().scimType()).isEqualTo("invalidFilter");
        assertThat(badFilter.getBody().schemas())
                .containsExactly("urn:ietf:params:scim:api:messages:2.0:Error");
    }

    @Test
    void quotaMapsTo403() {
        var response = handler.handleQuota(
                new QuotaExceededException(QuotaType.USER, UUID.randomUUID(), 5, 5));

        assertThat(response.getStatusCode().value()).isEqualTo(403);
    }

    // A firewall throws when a header it refuses is read, and as Spring Security words it the
    // message quotes the header. That is the client's error, and none of it goes into the answer
    // or, at any level, the log: the suite's own level would hide a line written at DEBUG.
    @Test
    void aRequestTheFirewallRefusesIsA400ThatQuotesNothing() {
        var logger = (Logger) LoggerFactory.getLogger(ScimErrorHandler.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.TRACE);
        try {
            var response = handler.handleRequestRejected(new RequestRejectedException(
                    "The request was rejected because the header: \"User-Agent \" has a value "
                            + "\"probe-marker\u0085\" that is not allowed."));

            assertThat(response.getStatusCode().value()).isEqualTo(400);
            assertThat(response.getBody().status()).isEqualTo("400");
            assertThat(response.getBody().scimType()).isNull();
            assertThat(response.getBody().detail()).doesNotContain("probe-marker");
            assertThat(appender.list).isEmpty();
        } finally {
            logger.setLevel(null);
            logger.detachAppender(appender);
        }
    }

    @Test
    void unexpectedFailuresBecomeOpaque500() {
        var response = handler.handleUnexpected(new IllegalStateException("secret detail"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().detail()).isEqualTo("Internal error");
    }
}
