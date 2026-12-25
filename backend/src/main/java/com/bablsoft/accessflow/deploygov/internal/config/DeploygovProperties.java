package com.bablsoft.accessflow.deploygov.internal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Tunables for the deployment-governance module.
 *
 * <ul>
 *   <li>{@code timeoutCheck} — cadence of {@code DeploymentTimeoutJob} (#692).</li>
 *   <li>{@code releaseCheck} — cadence of {@code ScheduledDeploymentReleaseJob} (#693).</li>
 *   <li>{@code escalationPollInterval} — cadence of {@code DeploymentReviewEscalationJob} (#985).</li>
 *   <li>{@code verificationCheck} — cadence of the post-deployment verification scan (epic #1022).</li>
 *   <li>{@code verificationRequestTimeout} — timeout of one verification check's HTTP call; zero or
 *       negative falls back to the default ({@code HttpClient} refuses a non-positive timeout).</li>
 *   <li>{@code verificationAllowedHosts} — pins the hosts verification checks may reach (exact or
 *       subdomain match); empty = no pin (loopback, link-local and metadata stay denied).</li>
 *   <li>{@code confirmLockTtl} — ceiling of the per-request lock a confirm-execution that runs its
 *       linked query requests holds (#1032). It covers the whole linked sequence, not one link,
 *       and only expires the lock — it never stops a run.</li>
 *   <li>{@code strandedAnalysisAfter} — how long a request may wait in {@code PENDING_AI} before
 *       {@code StrandedDeploymentAnalysisJob} treats its analysis as lost (#580). Keep it above the
 *       longest analysis: one model call may take ten minutes.</li>
 * </ul>
 *
 * <p>The jobs read their cadence keys directly through their {@code @Scheduled} placeholders; the
 * record is the typed home for the same keys, not a second source. {@code verificationCheck} has
 * no consumer until the sampling job (#1025); the timeout and allow-list feed
 * {@code internal.verification} (#1024). Keep exactly one constructor — a second one on a
 * {@code @ConfigurationProperties} record silently unbinds every property.
 */
@ConfigurationProperties("accessflow.deploygov")
public record DeploygovProperties(Duration timeoutCheck, Duration releaseCheck,
                                  Duration escalationPollInterval, Duration verificationCheck,
                                  Duration verificationRequestTimeout,
                                  List<String> verificationAllowedHosts,
                                  Duration confirmLockTtl,
                                  Duration strandedAnalysisAfter) {

    public DeploygovProperties {
        if (timeoutCheck == null) {
            timeoutCheck = Duration.ofMinutes(5);
        }
        if (releaseCheck == null) {
            releaseCheck = Duration.ofMinutes(1);
        }
        if (escalationPollInterval == null) {
            escalationPollInterval = Duration.ofMinutes(5);
        }
        if (verificationCheck == null) {
            verificationCheck = Duration.ofSeconds(30);
        }
        if (verificationRequestTimeout == null || verificationRequestTimeout.isZero()
                || verificationRequestTimeout.isNegative()) {
            verificationRequestTimeout = Duration.ofSeconds(10);
        }
        if (confirmLockTtl == null || confirmLockTtl.isZero() || confirmLockTtl.isNegative()) {
            confirmLockTtl = Duration.ofMinutes(30);
        }
        if (strandedAnalysisAfter == null || strandedAnalysisAfter.isZero()
                || strandedAnalysisAfter.isNegative()) {
            strandedAnalysisAfter = Duration.ofHours(1);
        }
        verificationAllowedHosts = verificationAllowedHosts == null
                ? List.of() : List.copyOf(verificationAllowedHosts);
    }
}
