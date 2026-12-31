package com.bablsoft.accessflow;

import com.bablsoft.accessflow.notifications.api.NotificationPreferenceService;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Notification preferences filter delivery and never eligibility (#1481). A reviewer who mutes review
 * requests is still a reviewer, so no other module may read a preference (#1483).
 */
@AnalyzeClasses(packages = "com.bablsoft.accessflow",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class NotificationPreferenceBoundaryTest {

    @ArchTest
    static final ArchRule notification_preferences_are_read_only_by_the_notifications_module =
            noClasses().that()
                    .resideOutsideOfPackage("com.bablsoft.accessflow.notifications..")
                    .should().dependOnClassesThat().areAssignableTo(NotificationPreferenceService.class)
                    .because("a preference says how a user is notified, never who may review or decide");
}
