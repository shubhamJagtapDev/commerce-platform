pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "commerce-platform"

include(":services:identity-access-service")
include(":services:catalog-service")
include(":services:order-processing-service")
include(":extensions:keycloak-registration-gate")
include(":tools:stripe-mock")
