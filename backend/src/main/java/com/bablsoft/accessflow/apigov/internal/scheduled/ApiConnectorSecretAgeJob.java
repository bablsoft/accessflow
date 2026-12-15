package com.bablsoft.accessflow.apigov.internal.scheduled;

import com.bablsoft.accessflow.apigov.internal.ApiConnectorCredentialAgeService;
import com.bablsoft.accessflow.apigov.internal.config.ApigovCredentialProperties;
import com.bablsoft.accessflow.apigov.internal.persistence.repo.ApiConnectorRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Warns org admins once per episode when a connector's AccessFlow-stored secrets pass
 * {@code accessflow.apigov.secret-max-age} (#1019). Notify-only: it never rotates or disables anything.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ApiConnectorSecretAgeJob {

    private final ApiConnectorRepository connectorRepository;
    private final ApiConnectorCredentialAgeService ageService;
    private final ApigovCredentialProperties properties;
    private final Clock clock;

    @Scheduled(fixedDelayString = "${accessflow.apigov.secret-age-check-interval:PT24H}")
    @SchedulerLock(name = "apiConnectorSecretAgeJob", lockAtMostFor = "PT30M", lockAtLeastFor = "PT30S")
    public void run() {
        var now = clock.instant();
        var threshold = now.minus(properties.secretMaxAge());
        var warned = 0;
        for (var id : connectorRepository.findSecretAgeCandidateIds(threshold)) {
            try {
                if (ageService.notifyIfStale(id, now)) {
                    warned++;
                }
            } catch (RuntimeException ex) {
                // One bad row must not abort the sweep; the next tick retries it.
                log.error("Failed to check credential age of API connector {}", id, ex);
            }
        }
        if (warned > 0) {
            log.info("API connector secret age pass: warned {} stale connector(s)", warned);
        }
    }
}
