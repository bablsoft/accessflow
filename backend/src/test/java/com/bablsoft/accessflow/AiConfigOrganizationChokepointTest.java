package com.bablsoft.accessflow;

import com.bablsoft.accessflow.ai.api.AiAnalyzerStrategy;
import com.bablsoft.accessflow.ai.api.GeneratedSqlResult;
import com.bablsoft.accessflow.core.api.DbType;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.util.Set;
import java.util.UUID;

import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.nameMatching;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AiAnalyzerStrategy} resolves an AI configuration by id alone, so nothing in it stops one
 * organization's request from being answered with another organization's provider key. Each class
 * that calls it checks the organization first, and this rule keeps that list closed: a new caller
 * fails the build until it is added here — which is the moment to make it ask
 * {@code AiConfigOrganizationGuard.requireOwnedBy} before the call.
 */
@AnalyzeClasses(packages = "com.bablsoft.accessflow",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class AiConfigOrganizationChokepointTest {

    /** By name: all of these are package-private. */
    private static final Set<String> CALLERS_THAT_CHECK_THE_ORGANIZATION = Set.of(
            // Ask AiConfigOrganizationGuard.requireOwnedBy before every call.
            "com.bablsoft.accessflow.ai.internal.DefaultAiAnalyzerService",
            "com.bablsoft.accessflow.ai.internal.DefaultTextToSqlService",
            "com.bablsoft.accessflow.ai.internal.DefaultApiCallAnalyzer",
            "com.bablsoft.accessflow.ai.internal.DefaultDeploymentAnalyzer",
            // The admin smoke test: loads the configuration in the caller's organization first.
            "com.bablsoft.accessflow.ai.internal.web.AdminAiConfigsController");

    private static final DescribedPredicate<JavaClass> NEITHER_A_STRATEGY_NOR_A_KNOWN_CALLER =
            new DescribedPredicate<>("are neither part of the strategy chain nor a caller that checks "
                    + "the organization") {
                @Override
                public boolean test(JavaClass javaClass) {
                    // A lambda or a nested class belongs to the class it is declared in.
                    var topLevel = javaClass.getName().replaceFirst("\\$.*", "");
                    return !javaClass.isAssignableTo(AiAnalyzerStrategy.class)
                            && !CALLERS_THAT_CHECK_THE_ORGANIZATION.contains(topLevel);
                }
            };

    /** {@code accessTargetWhere}, not {@code callMethodWhere}: a method reference is a way in too. */
    @ArchTest
    static final ArchRule the_analyzer_strategy_is_reached_only_where_the_organization_is_checked =
            noClasses().that(NEITHER_A_STRATEGY_NOR_A_KNOWN_CALLER)
                    .should().accessTargetWhere(target(owner(assignableTo(AiAnalyzerStrategy.class)))
                            .and(target(nameMatching("analyze|generateSql"))))
                    .because("the strategy resolves an ai_config by id alone; see docs/05-backend.md → "
                            + "\"An AI configuration is used only by its own organization\"");

    /** A rule that cannot fail proves nothing: it must flag both fixtures below. */
    @ArchTest
    static void the_rule_flags_a_call_and_a_method_reference_from_an_unlisted_class(JavaClasses production) {
        var violations = the_analyzer_strategy_is_reached_only_where_the_organization_is_checked
                .evaluate(new ClassFileImporter().importClasses(UnlistedCaller.class, UnlistedReferrer.class))
                .getFailureReport().getDetails();

        assertThat(violations).anyMatch(violation -> violation.contains(UnlistedCaller.class.getName()));
        assertThat(violations).anyMatch(violation -> violation.contains(UnlistedReferrer.class.getName()));
    }

    /** What a new caller looks like before it is listed. Test classes are not analyzed by the rule. */
    static final class UnlistedCaller {

        Object call(AiAnalyzerStrategy strategy) {
            return strategy.analyze("select 1", DbType.POSTGRESQL, null, "en", UUID.randomUUID());
        }
    }

    static final class UnlistedReferrer {

        interface Generator {
            GeneratedSqlResult generate(String prompt, DbType dbType, String schemaContext, String language,
                                        UUID aiConfigId);
        }

        Generator refer(AiAnalyzerStrategy strategy) {
            return strategy::generateSql;
        }
    }
}
