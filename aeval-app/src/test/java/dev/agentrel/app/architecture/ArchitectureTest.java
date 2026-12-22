package dev.agentrel.app.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Keeps the layering that makes implementations swappable: the engine and the harness stay free of Spring and of
 * the app, nothing depends on the demo except the demo command, and SQL lives only behind the store interfaces.
 */
@AnalyzeClasses(packages = "dev.agentrel", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule coreHasNoFrameworkOrOuterLayer = noClasses().that().resideInAPackage("dev.agentrel.core..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "dev.agentrel.harness..", "dev.agentrel.app..",
                    "dev.agentrel.demo..");

    @ArchTest
    static final ArchRule harnessHasNoFrameworkOrApp = noClasses().that().resideInAPackage("dev.agentrel.harness..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "dev.agentrel.app..", "dev.agentrel.demo..");

    @ArchTest
    static final ArchRule onlyTheDemoCommandKnowsTheDemo = noClasses().that().resideInAPackage("dev.agentrel.app..")
            .and().haveNameNotMatching("dev\\.agentrel\\.app\\.cli\\.DemoCommand(\\$.*)?")
            .should().dependOnClassesThat().resideInAPackage("dev.agentrel.demo..");

    /**
     * New code reaches the database only through a store interface. The classes listed here predate that rule and
     * still hold SQL; they move behind store interfaces when they are next reworked.
     */
    @ArchTest
    static final ArchRule sqlOnlyInStores = noClasses().that().resideInAPackage("dev.agentrel.app..")
            .and().resideOutsideOfPackage("..store.jdbc..")
            .and().doNotHaveFullyQualifiedName("dev.agentrel.app.tenancy.ApiKeyService")
            .and().doNotHaveFullyQualifiedName("dev.agentrel.app.tenancy.PlatformAudit")
            .and().doNotHaveFullyQualifiedName("dev.agentrel.app.platform.Metering")
            .and().doNotHaveFullyQualifiedName("dev.agentrel.app.platform.Retention")
            .and().doNotHaveFullyQualifiedName("dev.agentrel.app.review.ReviewService")
            .and().doNotHaveFullyQualifiedName("dev.agentrel.app.canary.AlertSink")
            .and().doNotHaveFullyQualifiedName("dev.agentrel.app.canary.CanaryService")
            .should().dependOnClassesThat().haveFullyQualifiedName("org.springframework.jdbc.core.simple.JdbcClient");

    @ArchTest
    static final ArchRule servicesUseStoreInterfacesNotJdbcClasses = noClasses().that().resideInAPackage("dev.agentrel.app..")
            .and().resideOutsideOfPackage("..store.jdbc..")
            .should().dependOnClassesThat().resideInAPackage("..store.jdbc..");
}
