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
    runtimeOnly(libs.micrometer.prometheus)
    runtimeOnly(libs.postgresql)

    testImplementation(testFixtures(project(":nirnay-messaging")))
    testImplementation(libs.jackson.yaml)
    testImplementation(libs.json.schema.validator)
}

tasks.register<JavaExec>("createApiKey") {
    group = "application"
    description = "Creates an API key: --args=\"<owner> CLIENT\" or --args=\"<owner> OPERATOR\""
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "io.github.airajena.nirnay.payouts.api.CreateApiKey"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
}

tasks.test {
    // One PostgreSQL and one Kafka at a time. Together they need more memory than Docker often has.
    mustRunAfter(":nirnay-messaging:test")
    // Starting Spring on a cold JVM takes most of the time, and that is faster without the second compiler.
    jvmArgs("-XX:TieredStopAtLevel=1")
    // Like the service itself, see PayoutsApplication.
    systemProperty("user.timezone", "UTC")
}
