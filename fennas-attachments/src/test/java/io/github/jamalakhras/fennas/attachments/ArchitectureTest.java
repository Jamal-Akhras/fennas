package io.github.jamalakhras.fennas.attachments;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(
        packages = "io.github.jamalakhras.fennas.attachments",
        importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule attachmentsDependOnlyOnCoreTheJdkAndTheirEngines = classes()
            .that()
            .resideInAPackage("io.github.jamalakhras.fennas.attachments..")
            .should()
            .onlyDependOnClassesThat()
            .resideInAnyPackage(
                    "io.github.jamalakhras.fennas.attachments..",
                    "io.github.jamalakhras.fennas.core..",
                    "java..",
                    "javax.imageio..",
                    "org.jspecify.annotations..",
                    "org.apache.pdfbox..",
                    "org.bytedeco..")
            .because("the module reads files with its engines and answers to core, nothing else");
}
