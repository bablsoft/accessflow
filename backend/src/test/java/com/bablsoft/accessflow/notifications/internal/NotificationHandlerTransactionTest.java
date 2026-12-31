package com.bablsoft.accessflow.notifications.internal;

import com.bablsoft.accessflow.core.events.QueryReadyForReviewEvent;
import com.bablsoft.accessflow.notifications.api.NotificationEventType;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link NotificationDispatcher} writes the recipients' inbox rows and then calls the channels, and
 * each write has to commit by itself. Two ways of declaring a handler that calls it break that
 * without failing anything:
 *
 * <ul>
 *   <li>With a transaction around the handler — an {@code @ApplicationModuleListener} has one — the
 *       rows join it. An exception that crosses a transactional method anywhere in the handler
 *       marks it rollback-only even when it is caught, and the rows are rolled back at commit. The
 *       transaction also holds a pooled connection while the channels answer.</li>
 *   <li>Waiting for the publisher's commit without {@code @Async}, the handler runs inside the
 *       after-commit callback, where the transaction that has just committed is still bound to the
 *       thread. Its writes join that transaction and are never committed.</li>
 * </ul>
 *
 * <p>The same goes for a listener that asks the {@link NotificationDeliveryPlanner} and delivers by
 * itself (#1484): a preference lookup that fails must not take the rows written after it along.
 */
@AnalyzeClasses(packages = "com.bablsoft.accessflow.notifications.internal",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class NotificationHandlerTransactionTest {

    private static final String WHERE_IT_IS_EXPLAINED =
            "see docs/08-notifications.md → \"No dispatching handler holds a transaction\"";

    private static final DescribedPredicate<JavaClass> DELIVER_NOTIFICATIONS =
            new DescribedPredicate<>("deliver notifications") {
                @Override
                public boolean test(JavaClass javaClass) {
                    return javaClass.getDirectDependenciesFromSelf().stream()
                            .map(Dependency::getTargetClass)
                            .anyMatch(target -> target.isEquivalentTo(NotificationDispatcher.class)
                                    || target.isEquivalentTo(NotificationDeliveryPlanner.class));
                }
            };

    /** On the method or on its class; {@code @ApplicationModuleListener} carries one. */
    private static final ArchCondition<JavaMethod> OPEN_NO_TRANSACTION =
            new ArchCondition<>("open no transaction") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    var transactional = method.isMetaAnnotatedWith(Transactional.class)
                            || method.getOwner().isMetaAnnotatedWith(Transactional.class);
                    events.add(new SimpleConditionEvent(method, !transactional,
                            method.getFullName() + (transactional ? " opens" : " does not open")
                                    + " a transaction"));
                }
            };

    @ArchTest
    static final ArchRule a_handler_that_dispatches_opens_no_transaction =
            methods().that().areDeclaredInClassesThat(DELIVER_NOTIFICATIONS)
                    .and().areMetaAnnotatedWith(EventListener.class)
                    .should(OPEN_NO_TRANSACTION)
                    .because("an inbox row must not share a transaction with the rest of the "
                            + "delivery; " + WHERE_IT_IS_EXPLAINED);

    @ArchTest
    static final ArchRule a_handler_that_waits_for_a_commit_runs_off_the_publishers_thread =
            methods().that().areDeclaredInClassesThat(DELIVER_NOTIFICATIONS)
                    .and().areMetaAnnotatedWith(TransactionalEventListener.class)
                    .should().beMetaAnnotatedWith(Async.class)
                    .because("inside the after-commit callback its writes join the transaction "
                            + "that has just committed and are never committed; "
                            + WHERE_IT_IS_EXPLAINED);

    /** A rule that cannot fail proves nothing: each must flag its own fixtures and no other. */
    @ArchTest
    static void each_rule_flags_the_handlers_it_is_for(JavaClasses production) {
        assertThat(violators(a_handler_that_dispatches_opens_no_transaction))
                .containsExactlyInAnyOrder(ModuleListenerHandler.class, TransactionalHandler.class,
                        TransactionalClassHandler.class, ModuleListenerThatAsksThePlanner.class);
        assertThat(violators(a_handler_that_waits_for_a_commit_runs_off_the_publishers_thread))
                .containsExactly(AfterCommitHandlerOnThePublishersThread.class);
    }

    private static final List<Class<?>> FIXTURES = List.of(ModuleListenerHandler.class,
            TransactionalHandler.class, TransactionalClassHandler.class,
            AfterCommitHandlerOnThePublishersThread.class, AfterCommitHandler.class,
            FallbackHandler.class, SynchronousHandler.class, ModuleListenerThatAsksThePlanner.class);

    private static List<Class<?>> violators(ArchRule rule) {
        var details = rule.evaluate(new ClassFileImporter().importClasses(FIXTURES))
                .getFailureReport().getDetails();
        return FIXTURES.stream()
                .filter(fixture -> details.stream()
                        .anyMatch(detail -> detail.contains(fixture.getName() + ".on(")))
                .toList();
    }

    /** What a new handler looks like when it is written the way the rest of the application is. */
    static final class ModuleListenerHandler {

        NotificationDispatcher dispatcher;

        @ApplicationModuleListener
        void on(QueryReadyForReviewEvent event) {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), 1);
        }
    }

    static final class ModuleListenerThatAsksThePlanner {

        NotificationDeliveryPlanner planner;

        @ApplicationModuleListener
        void on(QueryReadyForReviewEvent event) {
            planner.inAppRecipients(NotificationEventType.QUERY_SUBMITTED, Set.of());
        }
    }

    static final class TransactionalHandler {

        NotificationDispatcher dispatcher;

        @Async
        @Transactional
        @TransactionalEventListener(fallbackExecution = true)
        void on(QueryReadyForReviewEvent event) {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), 1);
        }
    }

    @Transactional
    static class TransactionalClassHandler {

        NotificationDispatcher dispatcher;

        @EventListener
        void on(QueryReadyForReviewEvent event) {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), 1);
        }
    }

    static final class AfterCommitHandlerOnThePublishersThread {

        NotificationDispatcher dispatcher;

        @TransactionalEventListener
        void on(QueryReadyForReviewEvent event) {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), 1);
        }
    }

    /** The three declarations the listeners use. Neither rule may flag them. */
    static final class AfterCommitHandler {

        NotificationDispatcher dispatcher;

        @Async
        @TransactionalEventListener
        void on(QueryReadyForReviewEvent event) {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), 1);
        }
    }

    static final class FallbackHandler {

        NotificationDispatcher dispatcher;

        @Async
        @TransactionalEventListener(fallbackExecution = true)
        void on(QueryReadyForReviewEvent event) {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), 1);
        }
    }

    static final class SynchronousHandler {

        NotificationDispatcher dispatcher;

        @EventListener
        void on(QueryReadyForReviewEvent event) {
            dispatcher.dispatchStageAdvanced(event.queryRequestId(), 1);
        }
    }
}
