package com.bablsoft.accessflow;

import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DatasourceLookupService#findRefsByAiConfigId} answers the delete of an AI configuration.
 * When it finds no use, it writes to the server log that the configuration is being deleted and
 * which datasources of other organizations lose its id. That is true only while the delete is the
 * caller, so this rule keeps that one method the only caller. Another method of the same service
 * is refused like any other class: a view that wants the list needs a lookup of its own.
 */
@AnalyzeClasses(packages = "com.bablsoft.accessflow",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class AiConfigInUseLookupChokepointTest {

    /** By name: the class is package-private. */
    private static final String THE_DELETING_SERVICE =
            "com.bablsoft.accessflow.ai.internal.DefaultAiConfigService";

    private static final String THE_DELETE = "delete";

    private static final DescribedPredicate<JavaAccess<?>> REACHES_THE_IN_USE_LOOKUP =
            target(owner(assignableTo(DatasourceLookupService.class)))
                    .and(target(name("findRefsByAiConfigId")));

    @ArchTest
    static final ArchRule the_in_use_lookup_is_reached_only_by_the_delete =
            reachedOnlyFrom(THE_DELETING_SERVICE, THE_DELETE);

    /** A rule that cannot fail proves nothing. Here the fixture below stands in for the service. */
    @ArchTest
    static void the_rule_flags_every_other_way_in_and_lets_the_delete_through(JavaClasses production) {
        var violations = reachedOnlyFrom(FixtureService.class.getName(), THE_DELETE)
                .evaluate(new ClassFileImporter().importClasses(
                        FixtureService.class, AnotherCaller.class, AnotherReferrer.class))
                .getFailureReport().getDetails();

        assertThat(violations)
                .anyMatch(violation -> violation.contains(FixtureService.class.getName() + ".read("));
        assertThat(violations).anyMatch(violation -> violation.contains(AnotherCaller.class.getName()));
        assertThat(violations).anyMatch(violation -> violation.contains(AnotherReferrer.class.getName()));
        // Nothing else: the call, the lambda and the method reference inside the fixture's delete pass.
        assertThat(violations).hasSize(3);
    }

    /** Rename the lookup and the rule above would match no call at all, and pass. */
    @ArchTest
    static void the_delete_does_reach_the_lookup(JavaClasses production) {
        assertThat(production.get(THE_DELETING_SERVICE).getAccessesFromSelf())
                .anyMatch(access -> REACHES_THE_IN_USE_LOOKUP.test(access)
                        && !comesFromElsewhereThan(THE_DELETING_SERVICE, THE_DELETE).test(access));
    }

    /** {@code accessTargetWhere}, not {@code callMethodWhere}: a method reference is a way in too. */
    private static ArchRule reachedOnlyFrom(String className, String methodName) {
        return noClasses()
                .should().accessTargetWhere(
                        REACHES_THE_IN_USE_LOOKUP.and(comesFromElsewhereThan(className, methodName)))
                .because("when it finds no use it logs that the configuration is being deleted; see "
                        + "docs/05-backend.md → \"An AI configuration is used only by its own "
                        + "organization\"");
    }

    /** A lambda counts as the method that declares it: that method is what ArchUnit reports. */
    private static DescribedPredicate<JavaAccess<?>> comesFromElsewhereThan(String className,
                                                                             String methodName) {
        return new DescribedPredicate<>("comes from elsewhere than %s.%s".formatted(className, methodName)) {
            @Override
            public boolean test(JavaAccess<?> access) {
                return !(access.getOriginOwner().getName().equals(className)
                        && access.getOrigin().getName().equals(methodName));
            }
        };
    }

    /** {@code delete} may ask in every form; {@code read}, in the same class, may not. */
    static final class FixtureService {

        Object delete(DatasourceLookupService lookup) {
            Supplier<Object> inALambda =
                    () -> lookup.findRefsByAiConfigId(UUID.randomUUID(), UUID.randomUUID());
            BiFunction<UUID, UUID, ?> asAReference = lookup::findRefsByAiConfigId;
            return List.of(lookup.findRefsByAiConfigId(UUID.randomUUID(), UUID.randomUUID()),
                    inALambda, asAReference);
        }

        Object read(DatasourceLookupService lookup) {
            return lookup.findRefsByAiConfigId(UUID.randomUUID(), UUID.randomUUID());
        }
    }

    /** What a second caller looks like. Test classes are not analyzed by the rule. */
    static final class AnotherCaller {

        Object call(DatasourceLookupService lookup) {
            return lookup.findRefsByAiConfigId(UUID.randomUUID(), UUID.randomUUID());
        }
    }

    static final class AnotherReferrer {

        BiFunction<UUID, UUID, ?> refer(DatasourceLookupService lookup) {
            return lookup::findRefsByAiConfigId;
        }
    }
}
