import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.tasks.compile.JavaCompile
import org.springframework.boot.gradle.tasks.run.BootRun

plugins {
    java
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    alias(libs.plugins.error.prone)
    alias(libs.plugins.spotless)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    compileOnly(libs.jspecify)
    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    errorprone(libs.error.prone.core)
    errorprone(libs.nullaway)

    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation(libs.archunit.junit5)
    // The real SDK is the client of the tests.
    testImplementation(libs.stripe.java)
    testImplementation(libs.java.uuid.generator)
    testCompileOnly(libs.jspecify)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // The JDK must not send a POST a second time. If it does, one SDK call becomes two calls.
    jvmArgs("-Dsun.net.http.retryPost=false")
}

// The local profile reads the .env file of the repository root.
tasks.named<BootRun>("bootRun") {
    workingDir = rootDir
}

spotless {
    java {
        palantirJavaFormat(libs.versions.palantir.java.format.get())
        target("src/*/java/**/*.java")
    }
}

// The formatter fails when the modules load it at the same time, so this module formats last.
tasks.named("spotlessJava") {
    mustRunAfter(
        ":services:catalog-service:spotlessJava",
        ":services:identity-access-service:spotlessJava",
        ":services:order-processing-service:spotlessJava",
        ":extensions:keycloak-registration-gate:spotlessJava",
    )
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.errorprone {
        disableWarningsInGeneratedCode.set(true)
        check("NullAway", CheckSeverity.ERROR)
        error("StringSplitter")
        option("NullAway:AnnotatedPackages", "com.commerce")
    }
}

tasks.named("check") {
    dependsOn("spotlessCheck")
}

dependencyLocking {
    lockAllConfigurations()
}
