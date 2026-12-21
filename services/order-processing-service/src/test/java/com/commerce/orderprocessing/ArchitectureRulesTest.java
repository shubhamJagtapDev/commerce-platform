package com.commerce.orderprocessing;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The rules of lld.md, sections 2.2 and 2.4. Each rule runs two times: on the application, where it must pass, and on
 * {@code com.commerce.archfixtures}, which breaks it on purpose, where it must fail.
 */
class ArchitectureRulesTest {

    private static final String APPLICATION = "com.commerce.orderprocessing";
    private static final String FIXTURES = "com.commerce.archfixtures";

    private static final List<String> MODULES =
            List.of("ordering", "inventory", "payment", "notification", "devcustomer", "devcatalog");

    /** For each package, the other application packages that it may use (lld.md, 2.2). */
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "ordering", Set.of("inventory", "payment", "notification", "shared", "platform"),
            "inventory", Set.of("shared", "platform"),
            "payment", Set.of("shared", "platform"),
            "notification", Set.of("shared", "platform"),
            "devcustomer", Set.of("ordering", "shared", "platform"),
            "devcatalog", Set.of("ordering", "inventory", "shared", "platform"),
            "faultinjection", Set.of("ordering", "payment", "shared", "platform"),
            "platform", Set.of("shared"),
            "shared", Set.of());

    @ParameterizedTest(name = "{0}")
    @MethodSource("rules")
    void theApplicationKeepsTheRule(String label, Function<String, ArchRule> rule, String unused) {
        rule.apply(APPLICATION).check(classesIn(APPLICATION));
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("rules")
    void theRuleFailsOnADeliberateViolation(String label, Function<String, ArchRule> rule, String violator) {
        JavaClasses fixtures = classesIn(FIXTURES);

        assertThatThrownBy(() -> rule.apply(FIXTURES).check(fixtures))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(violator);
    }

    /** Each row: the rule, and a fixture class that breaks it. */
    private static Stream<Arguments> rules() {
        return Stream.of(
                rule(
                        "1: sub-packages are private",
                        ArchitectureRulesTest::subPackagesArePrivate,
                        "ordering.pay.UsesAnotherModulesInside"),
                rule(
                        "2: modules depend as drawn",
                        ArchitectureRulesTest::modulesDependOnlyAsDrawn,
                        "payment.UsesOrdering"),
                rule(
                        "2: a module uses no unknown package",
                        ArchitectureRulesTest::modulesDependOnlyAsDrawn,
                        "inventory.UsesAnUnknownPackage"),
                rule(
                        "2: an unknown package uses no module",
                        ArchitectureRulesTest::modulesDependOnlyAsDrawn,
                        "util.UsesAModule"),
                rule(
                        "3: only payment.stripe uses Stripe",
                        ArchitectureRulesTest::onlyTheStripePackageUsesStripe,
                        "ordering.pay.UsesStripe"),
                rule(
                        "4: shared uses no framework",
                        ArchitectureRulesTest::decisionsAndSharedTypesUseNoFramework,
                        "shared.UsesSpring"),
                rule(
                        "4: a decision uses no framework",
                        ArchitectureRulesTest::decisionsAndSharedTypesUseNoFramework,
                        "ordering.recovery.RecoveryDecision"),
                rule(
                        "4: a nested step uses no framework",
                        ArchitectureRulesTest::decisionsAndSharedTypesUseNoFramework,
                        "ordering.recovery.NextStep$Retry"),
                rule("5: JPA only in the JPA modules", ArchitectureRulesTest::jpaOnlyInJpaModules, "ordering.UsesJpa"),
                rule(
                        "5: JdbcClient only in the JDBC modules",
                        ArchitectureRulesTest::jdbcClientOnlyInJdbcModules,
                        "notification.UsesJdbcClient"),
                rule(
                        "6: one class has the advice",
                        ArchitectureRulesTest::onlyTheGlobalHandlerMapsExceptions,
                        "ordering.SecondHandler"),
                rule(
                        "6: one class maps exceptions",
                        ArchitectureRulesTest::onlyTheGlobalHandlerMapsExceptions,
                        "ordering.LocalExceptionHandler"),
                rule(
                        "7: only faultinjection uses itself",
                        ArchitectureRulesTest::onlyFaultInjectionUsesFaultInjection,
                        "ordering.UsesFaultInjection"));
    }

    private static Arguments rule(String label, Function<String, ArchRule> rule, String violator) {
        return Arguments.of(label, rule, violator);
    }

    private static ArchRule subPackagesArePrivate(String root) {
        return CompositeArchRule.of(MODULES.stream()
                .<ArchRule>map(module -> noClasses()
                        .that()
                        .resideOutsideOfPackage(root + "." + module + "..")
                        .and()
                        .resideOutsideOfPackage(root + ".faultinjection..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage(root + "." + module + ".*..")
                        .allowEmptyShould(true))
                .toList());
    }

    /** The allowed arrows have no cycle, so a module that keeps to them cannot make one. */
    private static ArchRule modulesDependOnlyAsDrawn(String root) {
        List<ArchRule> arrows = ALLOWED.entrySet().stream()
                .<ArchRule>map(entry -> {
                    List<String> allowed = new ArrayList<>();
                    allowed.add(root + "." + entry.getKey() + "..");
                    entry.getValue().forEach(target -> allowed.add(root + "." + target + ".."));
                    return noClasses()
                            .that()
                            .resideInAPackage(root + "." + entry.getKey() + "..")
                            .should()
                            .dependOnClassesThat(resideInAPackage(root + "..")
                                    .and(JavaClass.Predicates.resideOutsideOfPackages(allowed.toArray(String[]::new))))
                            .allowEmptyShould(true);
                })
                .toList();
        String[] known =
                ALLOWED.keySet().stream().map(name -> root + "." + name + "..").toArray(String[]::new);
        // Without this, a new package could use any module. The root package holds only the application class.
        ArchRule unknownPackages = noClasses()
                .that()
                .resideOutsideOfPackages(known)
                .and()
                .resideOutsideOfPackage(root)
                .should()
                .dependOnClassesThat()
                .resideInAPackage(root + "..")
                .allowEmptyShould(true);
        return CompositeArchRule.of(arrows).and(unknownPackages);
    }

    private static ArchRule onlyTheStripePackageUsesStripe(String root) {
        return noClasses()
                .that()
                .resideOutsideOfPackage(root + ".payment.stripe..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("com.stripe..")
                .allowEmptyShould(true);
    }

    private static ArchRule decisionsAndSharedTypesUseNoFramework(String root) {
        return noClasses()
                .that(resideInAPackage(root + ".shared..")
                        .or(named(root + ".ordering.recovery.RecoveryDecision"))
                        .or(named(root + ".ordering.recovery.NextStep")))
                .should()
                .dependOnClassesThat(resideInAnyPackage(
                        "org.springframework..",
                        "java.sql..",
                        "javax.sql..",
                        "java.net.http..",
                        "jakarta..",
                        "org.hibernate..",
                        "com.stripe.."))
                .allowEmptyShould(true);
    }

    /** The class and the classes inside it, for example each step record inside {@code NextStep}. */
    private static DescribedPredicate<JavaClass> named(String fullName) {
        return DescribedPredicate.describe(
                fullName,
                javaClass -> javaClass.getName().equals(fullName)
                        || javaClass.getName().startsWith(fullName + "$"));
    }

    private static ArchRule jpaOnlyInJpaModules(String root) {
        return noClasses()
                .that()
                .resideOutsideOfPackages(root + ".notification..", root + ".devcustomer..", root + ".devcatalog..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("jakarta.persistence..")
                .allowEmptyShould(true);
    }

    private static ArchRule jdbcClientOnlyInJdbcModules(String root) {
        return noClasses()
                .that()
                .resideOutsideOfPackages(
                        root + ".ordering..",
                        root + ".inventory..",
                        root + ".payment..",
                        root + ".platform.persistence..")
                .should()
                .dependOnClassesThat()
                .areAssignableTo(JdbcClient.class)
                .allowEmptyShould(true);
    }

    private static ArchRule onlyTheGlobalHandlerMapsExceptions(String root) {
        String handler = root + ".platform.problem.GlobalProblemHandler";
        return CompositeArchRule.of(List.of(
                noClasses()
                        .that()
                        .doNotHaveFullyQualifiedName(handler)
                        .should()
                        .beAnnotatedWith(RestControllerAdvice.class)
                        .orShould()
                        .beAnnotatedWith(ControllerAdvice.class)
                        .allowEmptyShould(true),
                noMethods()
                        .that()
                        .areDeclaredInClassesThat()
                        .doNotHaveFullyQualifiedName(handler)
                        .should()
                        .beAnnotatedWith(ExceptionHandler.class)
                        .allowEmptyShould(true)));
    }

    private static ArchRule onlyFaultInjectionUsesFaultInjection(String root) {
        return noClasses()
                .that()
                .resideOutsideOfPackage(root + ".faultinjection..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(root + ".faultinjection..")
                .allowEmptyShould(true);
    }

    private static JavaClasses classesIn(String root) {
        return new ClassFileImporter()
                .withImportOption(root.equals(APPLICATION) ? new ImportOption.DoNotIncludeTests() : location -> true)
                .importPackages(root);
    }
}
