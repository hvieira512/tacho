package io.github.hvieira512.tacho.domain;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "io.github.hvieira512.tacho.domain", importOptions = ImportOption.DoNotIncludeTests.class)
class DomainDependencyTest {

    @ArchTest
    static final ArchRule domain_depends_only_on_java_and_events = classes()
            .that().resideInAPackage("io.github.hvieira512.tacho.domain..")
            .should().onlyDependOnClassesThat().resideInAnyPackage(
                    "java..",
                    "io.github.hvieira512.tacho.domain..",
                    "io.github.hvieira512.tacho.events..")
            .allowEmptyShould(true);
}
