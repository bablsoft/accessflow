package com.bablsoft.accessflow;

import com.bablsoft.accessflow.core.api.DatasourceLookupService;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.util.UUID;
import java.util.function.BiFunction;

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
 * caller, so this rule keeps it the only one: a view that wants the list needs a lookup of its own.
 */
@AnalyzeClasses(packages = "com.bablsoft.accessflow",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class AiConfigInUseLookupChokepointTest {

    /** By name: the class is package-private. Its {@code delete} is the caller. */
    private static final String THE_DELETING_SERVICE =
            "com.bablsoft.accessflow.ai.internal.DefaultAiConfigService";

    private static final DescribedPredicate<JavaClass> NOT_THE_DELETING_SERVICE =
            new DescribedPredicate<>("are not the service that deletes an AI configuration") {
                @Override
                public boolean test(JavaClass javaClass) {
                    // A lambda or a nested class belongs to the class it is declared in.
                    return !THE_DELETING_SERVICE.equals(javaClass.getName().replaceFirst("\\$.*", ""));
                }
            };

    /** {@code accessTargetWhere}, not {@code callMethodWhere}: a method reference is a way in too. */
    @ArchTest
    static final ArchRule the_in_use_lookup_is_reached_only_by_the_delete =
            noClasses().that(NOT_THE_DELETING_SERVICE)
                    .should().accessTargetWhere(target(owner(assignableTo(DatasourceLookupService.class)))
                            .and(target(name("findRefsByAiConfigId"))))
                    .because("when it finds no use it logs that the configuration is being deleted; see "
                            + "docs/05-backend.md → \"An AI configuration is used only by its own "
                            + "organization\"");

    /** A rule that cannot fail proves nothing: it must flag both fixtures below. */
    @ArchTest
    static void the_rule_flags_a_call_and_a_method_reference_from_another_class(JavaClasses production) {
        var violations = the_in_use_lookup_is_reached_only_by_the_delete
                .evaluate(new ClassFileImporter().importClasses(AnotherCaller.class, AnotherReferrer.class))
                .getFailureReport().getDetails();

        assertThat(violations).anyMatch(violation -> violation.contains(AnotherCaller.class.getName()));
        assertThat(violations).anyMatch(violation -> violation.contains(AnotherReferrer.class.getName()));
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
