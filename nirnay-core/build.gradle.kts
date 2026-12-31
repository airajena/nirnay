// The rules: verdict, books, next action. Plain Java without any dependency at run time (NFR-7).

plugins {
    id("nirnay.java-conventions")
    alias(libs.plugins.pitest)
}

dependencies {
    testImplementation(libs.archunit)
}

// NFR-8: at least 95% of the lines run in the tests ...
tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test)
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "0.95".toBigDecimal()
            }
        }
    }
}

// ... and at least 90% of small, planted changes to the code are noticed by them.
pitest {
    pitestVersion = libs.versions.pitest
    junit5PluginVersion = libs.versions.pitestJunit
    targetClasses = listOf("io.github.airajena.nirnay.core.*")
    mutators = listOf("STRONGER")
    mutationThreshold = 90
    threads = 4
    outputFormats = listOf("HTML", "XML")
    timestampedReports = false
}

tasks.check {
    dependsOn(tasks.jacocoTestCoverageVerification, tasks.pitest)
}
