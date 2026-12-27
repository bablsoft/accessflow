package com.bablsoft.accessflow;

import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins how a listener method is declared when one of its event's publishers holds no transaction.
 * An after-commit-only listener ({@code @ApplicationModuleListener}) is silently never called for
 * such an event, so the handler must fall back to running without one.
 */
public final class EventListenerDeclarations {

    private EventListenerDeclarations() {
    }

    /**
     * The handler runs asynchronously, after the commit when there is one and at once when there is
     * none, and opens no transaction of its own — one would hold a pooled connection for as long as
     * the handler's slowest outbound call takes.
     */
    public static void assertRunsWithoutAPublisherTransaction(Class<?> listener, String handler) {
        var method = assertFallsBack(listener, handler);
        assertThat(method.getAnnotation(Transactional.class)).isNull();
    }

    /** As above, for a handler whose work needs a transaction of its own. */
    public static void assertRunsInItsOwnTransactionWithoutAPublisherTransaction(Class<?> listener,
                                                                                 String handler) {
        var transactional = assertFallsBack(listener, handler).getAnnotation(Transactional.class);
        assertThat(transactional).isNotNull();
        assertThat(transactional.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    private static Method assertFallsBack(Class<?> listener, String handler) {
        var method = Arrays.stream(listener.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(handler))
                .findFirst()
                .orElseThrow(() -> new AssertionError(listener.getSimpleName() + "." + handler));
        assertThat(method.getAnnotation(Async.class)).isNotNull();
        var declaration = method.getAnnotation(TransactionalEventListener.class);
        assertThat(declaration).isNotNull();
        assertThat(declaration.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
        assertThat(declaration.fallbackExecution()).isTrue();
        return method;
    }
}
