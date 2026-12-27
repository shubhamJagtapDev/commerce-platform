package com.commerce.stripemock;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

/**
 * T116-11: the two rules of lld.md, section 2.2. Each rule runs on the application, where it must pass, and on
 * {@code com.commerce.stripemockarchfixtures}, which breaks it on purpose, where it must fail.
 */
class ArchitectureRulesTest {

    private static final String APPLICATION = "com.commerce.stripemock";
    private static final String FIXTURES = "com.commerce.stripemockarchfixtures";

    @Test
    void nothingOutsideControlUsesControl() {
        JavaClasses application = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(APPLICATION);

        onlyControlUsesControl(APPLICATION).check(application);
    }

    @Test
    void thePackagesHaveNoCycle() {
        JavaClasses application = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(APPLICATION);

        noCycle(APPLICATION).check(application);
    }

    @Test
    void theControlRuleFailsOnADeliberateViolation() {
        JavaClasses fixtures = new ClassFileImporter().importPackages(FIXTURES);

        assertThatThrownBy(() -> onlyControlUsesControl(FIXTURES).check(fixtures))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("UsesControl");
    }

    @Test
    void theCycleRuleFailsOnADeliberateViolation() {
        JavaClasses fixtures = new ClassFileImporter().importPackages(FIXTURES);

        assertThatThrownBy(() -> noCycle(FIXTURES).check(fixtures))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Cycle detected");
    }

    /** A folder inside a package is another package, so a cycle between the two counts. */
    @Test
    void theCycleRuleSeesAPackageInsideAnother() {
        JavaClasses fixtures = new ClassFileImporter().importPackages(FIXTURES + ".nested");

        assertThatThrownBy(() -> noCycle(FIXTURES).check(fixtures))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Cycle detected");
    }

    private static ArchRule onlyControlUsesControl(String root) {
        return noClasses()
                .that()
                .resideOutsideOfPackage(root + ".control..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(root + ".control..");
    }

    private static ArchRule noCycle(String root) {
        return slices().matching(root + ".(**)").should().beFreeOfCycles();
    }
}
