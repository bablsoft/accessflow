package com.bablsoft.accessflow.scheduling.internal;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class AsyncConfigurationTest {

    private final AsyncConfiguration configuration = new AsyncConfiguration();

    @Test
    void executorRunsTasksOnNamedVirtualThreads() throws Exception {
        var thread = new CompletableFuture<Thread>();

        configuration.getAsyncExecutor().execute(() -> thread.complete(Thread.currentThread()));

        var worker = thread.get(5, TimeUnit.SECONDS);
        assertThat(worker.isVirtual()).isTrue();
        assertThat(worker.getName()).startsWith("async-");
        assertThat(worker).isNotSameAs(Thread.currentThread());
    }

    @Test
    void uncaughtExceptionHandlerLogsWithoutRethrowing() throws Exception {
        var method = Object.class.getMethod("toString");

        assertThatCode(() -> configuration.getAsyncUncaughtExceptionHandler()
                .handleUncaughtException(new IllegalStateException("boom"), method))
                .doesNotThrowAnyException();
    }
}
