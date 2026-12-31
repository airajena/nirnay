// The service that accepts payouts, stores facts and keeps the books.

plugins {
    id("nirnay.java-conventions")
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(project(":nirnay-core"))
    implementation(project(":nirnay-messaging"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.actuator)
    implementation(libs.spring.boot.flyway)
    implementation(libs.spring.boot.jdbc)
    implementation(libs.spring.boot.webmvc)
    implementation(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(libs.awaitility)
    testImplementation(libs.jackson.yaml)
    testImplementation(libs.json.schema.validator)
    testImplementation(libs.postgresql)
    testImplementation(libs.spring.boot.test)
    testImplementation(libs.testcontainers.kafka)
    testImplementation(libs.testcontainers.postgresql)
}

tasks.register<JavaExec>("createApiKey") {
    group = "application"
    description = "Creates an API key: --args=\"<owner> CLIENT\" or --args=\"<owner> OPERATOR\""
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "io.github.airajena.nirnay.payouts.api.CreateApiKey"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
}

tasks.test {
    // Starting Spring on a cold JVM takes most of the time, and that is faster without the second compiler.
    jvmArgs("-XX:TieredStopAtLevel=1")
    // Like the service itself, see PayoutsApplication.
    systemProperty("user.timezone", "UTC")
}
