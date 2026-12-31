pluginManagement {
    includeBuild("build-logic")
}

plugins {
    // Downloads the JDK that the build asks for, if the machine does not have it.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "nirnay"

include(
    "nirnay-bank",
    "nirnay-core",
    "nirnay-gateway",
    "nirnay-messaging",
    "nirnay-payouts",
    "nirnay-sim",
    "nirnay-system",
)
