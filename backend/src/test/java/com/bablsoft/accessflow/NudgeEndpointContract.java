package com.bablsoft.accessflow;

import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

/** What every {@code POST …/nudge} endpoint answers (#1455), for a request whose cooldown is over. */
public final class NudgeEndpointContract {

    private NudgeEndpointContract() {
    }

    public static void verify(WebApplicationContext context, String uri, String submitterToken,
                              String reviewerToken, Runnable decide) {
        var mvc = MockMvcTester.from(context, builder -> builder.apply(springSecurity()).build());

        assertThat(get(mvc, uri, submitterToken)).bodyJson().hasPath("$.nudge_available_at");
        var reviewers = get(mvc, uri, reviewerToken);
        assertThat(reviewers).hasStatus(200);
        assertThat(reviewers).bodyJson().doesNotHavePath("$.nudge_available_at");
        assertThat(nudge(mvc, uri, reviewerToken)).hasStatus(403);

        var sent = nudge(mvc, uri, submitterToken);
        assertThat(sent).hasStatus(204);
        assertThat(sent).body().isEmpty();

        var tooSoon = nudge(mvc, uri, submitterToken);
        assertThat(tooSoon).hasStatus(429);
        assertThat(Long.parseLong(tooSoon.getResponse().getHeader(HttpHeaders.RETRY_AFTER))).isPositive();
        assertThat(tooSoon).bodyJson().extractingPath("$.error").isEqualTo("REVIEW_NUDGE_TOO_SOON");
        assertThat(tooSoon).bodyJson().hasPath("$.nudge_available_at");

        decide.run();
        var decided = nudge(mvc, uri, submitterToken);
        assertThat(decided).hasStatus(409);
        assertThat(decided).bodyJson().extractingPath("$.error").isEqualTo("REVIEW_NUDGE_NOT_PENDING");
    }

    private static MvcTestResult get(MockMvcTester mvc, String uri, String token) {
        return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
    }

    private static MvcTestResult nudge(MockMvcTester mvc, String uri, String token) {
        return mvc.post().uri(uri + "/nudge").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange();
    }
}
