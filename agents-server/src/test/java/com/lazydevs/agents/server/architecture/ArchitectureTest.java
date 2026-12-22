package com.lazydevs.agents.server.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Keeps the layering that makes implementations swappable: the engine and the harness stay free of Spring and of
 * the app, nothing depends on the demo except the demo command, and SQL lives only behind the store interfaces.
 */
@AnalyzeClasses(packages = "com.lazydevs.agents", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule coreHasNoFrameworkOrOuterLayer = noClasses().that().resideInAPackage("com.lazydevs.agents.eval..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "com.lazydevs.agents.runtime..", "com.lazydevs.agents.server..",
                    "com.lazydevs.agents.demo..");

    @ArchTest
    static final ArchRule harnessHasNoFrameworkOrApp = noClasses().that().resideInAPackage("com.lazydevs.agents.runtime..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "com.lazydevs.agents.server..", "com.lazydevs.agents.demo..");

    @ArchTest
    static final ArchRule contractsHaveNoFrameworkOrImplementations = noClasses().that().resideInAPackage("com.lazydevs.agents.api..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "com.lazydevs.agents.store..",
                    "com.lazydevs.agents.providers..", "com.lazydevs.agents.autoconfigure..", "com.lazydevs.agents.tools..", "com.lazydevs.agents.server..",
                    "com.lazydevs.agents.demo..");

    @ArchTest
    static final ArchRule theServerUsesNoImplementationDirectly = noClasses().that().resideInAPackage("com.lazydevs.agents.server..")
            .should().dependOnClassesThat().resideInAnyPackage("com.lazydevs.agents.store.jdbc..", "com.lazydevs.agents.autoconfigure..",
                    "com.lazydevs.agents.tools..");

    @ArchTest
    static final ArchRule onlyTheDemoCommandKnowsTheDemo = noClasses().that().resideInAPackage("com.lazydevs.agents.server..")
            .and().haveNameNotMatching("com\\.lazydevs\\.agents\\.server\\.cli\\.DemoCommand(\\$.*)?")
            .should().dependOnClassesThat().resideInAPackage("com.lazydevs.agents.demo..");

    /** Services reach the database only through store interfaces; SQL lives in the JDBC store module. */
    @ArchTest
    static final ArchRule sqlOnlyInStores = noClasses().that().resideInAPackage("com.lazydevs.agents.server..")
            .should().dependOnClassesThat().resideInAPackage("org.springframework.jdbc..");

    @ArchTest
    static final ArchRule servicesUseStoreInterfacesNotJdbcClasses = noClasses().that().resideInAPackage("com.lazydevs.agents.server..")
            .and().resideOutsideOfPackage("..store.jdbc..")
            .should().dependOnClassesThat().resideInAPackage("..store.jdbc..");
}
