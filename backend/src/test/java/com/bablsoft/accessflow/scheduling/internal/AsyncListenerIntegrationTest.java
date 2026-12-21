package com.bablsoft.accessflow.scheduling.internal;

import com.bablsoft.accessflow.TestcontainersConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.context.ImportTestcontainers;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins that {@code @ApplicationModuleListener} really is asynchronous. Without {@code @EnableAsync}
 * the listener ran inline in the publisher's after-commit callback, opening its REQUIRES_NEW
 * transaction while the publisher's connection was still held; a chain of such listeners held one
 * pool connection per link and exhausted the pool under concurrent requests.
 */
@SpringBootTest
@ImportTestcontainers(TestcontainersConfig.class)
@Import(AsyncListenerIntegrationTest.ProbeConfiguration.class)
class AsyncListenerIntegrationTest {

    record ProbeEvent(CompletableFuture<Thread> listenerThread) {
    }

    static class ProbeListener {
        @ApplicationModuleListener
        void on(ProbeEvent event) {
            event.listenerThread().complete(Thread.currentThread());
        }
    }

    @TestConfiguration
    static class ProbeConfiguration {
        @Bean
        ProbeListener asyncProbeListener() {
            return new ProbeListener();
        }
    }

    @Autowired ApplicationEventPublisher publisher;
    @Autowired TransactionTemplate transactionTemplate;

    @Test
    @DisplayName("an @ApplicationModuleListener runs after commit on another (virtual) thread")
    void moduleListenerRunsOffThePublisherThread() throws Exception {
        var listenerThread = new CompletableFuture<Thread>();

        transactionTemplate.executeWithoutResult(
                status -> publisher.publishEvent(new ProbeEvent(listenerThread)));

        var worker = listenerThread.get(10, TimeUnit.SECONDS);
        assertThat(worker).isNotSameAs(Thread.currentThread());
        assertThat(worker.isVirtual()).isTrue();
    }
}
