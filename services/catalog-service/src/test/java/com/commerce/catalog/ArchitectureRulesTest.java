package com.commerce.catalog;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.commerce.catalog.config.GlobalProblemHandler;
import com.commerce.catalog.problem.CatalogProblemException;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

class ArchitectureRulesTest {

    @Test
    void domainCodeDoesNotDependOnWebOrPersistenceFrameworks() {
        noClasses()
                .that()
                .resideInAPackage("..domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "jakarta.persistence..",
                        "org.hibernate..",
                        "com.commerce.catalog.problem..")
                .allowEmptyShould(true)
                .check(applicationClasses());
    }

    @Test
    void controllersDoNotDependDirectlyOnJpaRepositories() {
        noClasses()
                .that()
                .areAnnotatedWith(RestController.class)
                .should()
                .dependOnClassesThat()
                .areAssignableTo(JpaRepository.class)
                .check(applicationClasses());
    }

    @Test
    void onlyTheGlobalHandlerMapsExceptionsToResponses() {
        noClasses()
                .that()
                .doNotHaveFullyQualifiedName(GlobalProblemHandler.class.getName())
                .should()
                .beAnnotatedWith(RestControllerAdvice.class)
                .orShould()
                .beAnnotatedWith(ControllerAdvice.class)
                .check(applicationClasses());
        noMethods()
                .that()
                .areDeclaredInClassesThat()
                .doNotHaveFullyQualifiedName(GlobalProblemHandler.class.getName())
                .should()
                .beAnnotatedWith(ExceptionHandler.class)
                .check(applicationClasses());
    }

    @Test
    void everyCatalogExceptionIsAProblemException() {
        classes()
                .that()
                .haveSimpleNameEndingWith("Exception")
                .should()
                .beAssignableTo(CatalogProblemException.class)
                .check(applicationClasses());
    }

    private static JavaClasses applicationClasses() {
        return new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("com.commerce.catalog");
    }
}
