package com.bablsoft.accessflow.deploygov.internal.verification;

import com.bablsoft.accessflow.deploygov.api.DeploymentVerificationConfig;
import com.bablsoft.accessflow.deploygov.api.HttpHealthCheck;
import com.bablsoft.accessflow.deploygov.api.IllegalDeploymentVerificationConfigException;
import com.bablsoft.accessflow.deploygov.api.PromqlThresholdCheck;
import com.bablsoft.accessflow.deploygov.api.VerificationCheck;
import com.bablsoft.accessflow.deploygov.api.VerificationCredentialType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Write-time rules Bean Validation cannot express (#1024): window and interval bounds, a failure
 * threshold the window can actually reach, unique check names, and every URL parsing and passing
 * {@link VerificationTargetPolicy} — resolution included, so a typo fails now, not at sample time.
 * A check carrying a credential (#1333) must target {@code https} and, for a {@code HEADER}
 * credential, name a header that is an HTTP token outside {@link #DENIED_HEADERS}. Runs on the
 * config after {@link VerificationCredentialResolver}. Throws on the first violation.
 */
@Component
@RequiredArgsConstructor
public class DeploymentVerificationConfigValidator {

    static final Duration MIN_WINDOW = Duration.ofMinutes(1);
    static final Duration MAX_WINDOW = Duration.ofHours(24);
    static final Duration MIN_SAMPLE_INTERVAL = Duration.ofSeconds(30);

    static final String WINDOW_OUT_OF_RANGE = "window_out_of_range";
    static final String SAMPLE_INTERVAL_OUT_OF_RANGE = "sample_interval_out_of_range";
    static final String FAILURE_THRESHOLD_EXCEEDS_SAMPLES = "failure_threshold_exceeds_samples";
    static final String PIPELINE_FAILURE_THRESHOLD_OUT_OF_RANGE =
            "pipeline_failure_threshold_out_of_range";
    static final String DUPLICATE_CHECK_NAME = "duplicate_check_name";
    static final String INVALID_URL = "invalid_url";
    static final String CREDENTIAL_REQUIRES_HTTPS = "credential_requires_https";
    static final String INVALID_CREDENTIAL_HEADER = "invalid_credential_header";
    static final int HEADER_NAME_MAX = 128;

    /** Headers the fetcher sets itself, the JDK client refuses, or that must not leave AccessFlow. */
    static final Set<String> DENIED_HEADERS = Set.of("host", "content-length", "connection",
            "expect", "upgrade", "transfer-encoding", "te", "trailer", "keep-alive", "accept");
    private static final String TOKEN_SPECIALS = "!#$%&'*+-.^_`|~";

    private final VerificationTargetPolicy targetPolicy;

    public void validate(DeploymentVerificationConfig config) {
        var window = config.window();
        var interval = config.sampleInterval();
        if (window == null || window.compareTo(MIN_WINDOW) < 0 || window.compareTo(MAX_WINDOW) > 0) {
            throw new IllegalDeploymentVerificationConfigException(WINDOW_OUT_OF_RANGE, null);
        }
        if (interval == null || interval.compareTo(MIN_SAMPLE_INTERVAL) < 0 || interval.compareTo(window) > 0) {
            throw new IllegalDeploymentVerificationConfigException(SAMPLE_INTERVAL_OUT_OF_RANGE, null);
        }
        if (config.failureThreshold() > window.dividedBy(interval)) {
            throw new IllegalDeploymentVerificationConfigException(FAILURE_THRESHOLD_EXCEEDS_SAMPLES, null);
        }
        // Not bounded by window / interval: pushed samples are not paced by the sample interval.
        var pipelineThreshold = config.pipelineFailureThreshold();
        if (pipelineThreshold != null && (pipelineThreshold < 1 || pipelineThreshold > 20)) {
            throw new IllegalDeploymentVerificationConfigException(
                    PIPELINE_FAILURE_THRESHOLD_OUT_OF_RANGE, null);
        }
        var names = new HashSet<String>();
        for (var check : config.checks()) {
            if (!names.add(check.name())) {
                throw new IllegalDeploymentVerificationConfigException(DUPLICATE_CHECK_NAME, check.name());
            }
            validateTarget(check);
        }
    }

    private void validateTarget(VerificationCheck check) {
        var url = switch (check) {
            case HttpHealthCheck http -> http.url();
            case PromqlThresholdCheck promql -> promql.prometheusUrl();
        };
        var uri = parse(url, check.name());
        // The evaluator appends /api/v1/query?query=… to the base, so it cannot carry its own.
        if (check instanceof PromqlThresholdCheck && (uri.getRawQuery() != null || uri.getRawFragment() != null)) {
            throw new IllegalDeploymentVerificationConfigException(INVALID_URL, check.name());
        }
        validateCredential(check, uri);
        targetPolicy.check(uri).ifPresent(reason -> {
            throw new IllegalDeploymentVerificationConfigException(reason, check.name());
        });
    }

    private static void validateCredential(VerificationCheck check, URI uri) {
        var credential = check.credential();
        if (credential == null) {
            return;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalDeploymentVerificationConfigException(CREDENTIAL_REQUIRES_HTTPS, check.name());
        }
        if (credential.type() == null || credential.type() == VerificationCredentialType.HEADER
                && !isAllowedHeaderName(credential.headerName())) {
            throw new IllegalDeploymentVerificationConfigException(INVALID_CREDENTIAL_HEADER, check.name());
        }
    }

    static boolean isAllowedHeaderName(String name) {
        if (name == null || name.isEmpty() || name.length() > HEADER_NAME_MAX) {
            return false;
        }
        for (var i = 0; i < name.length(); i++) {
            var c = name.charAt(i);
            var alphaNum = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
            if (!alphaNum && TOKEN_SPECIALS.indexOf(c) < 0) {
                return false;
            }
        }
        var lower = name.toLowerCase(Locale.ROOT);
        return !DENIED_HEADERS.contains(lower) && !lower.startsWith("proxy-");
    }

    private static URI parse(String url, String checkName) {
        try {
            var uri = new URI(url == null ? "" : url.strip());
            if (!uri.isAbsolute() || uri.isOpaque()) {
                throw new IllegalDeploymentVerificationConfigException(INVALID_URL, checkName);
            }
            return uri;
        } catch (URISyntaxException ex) {
            throw new IllegalDeploymentVerificationConfigException(INVALID_URL, checkName);
        }
    }
}
