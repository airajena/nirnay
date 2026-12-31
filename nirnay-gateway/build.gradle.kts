// The only service that talks to banks. It sends each attempt at most once, asks for results, and takes callbacks.

plugins {
    id("nirnay.java-conventions")
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(project(":nirnay-messaging"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.actuator)
    implementation(libs.spring.boot.flyway)
    implementation(libs.spring.boot.jdbc)
    implementation(libs.spring.boot.webmvc)
    implementation(libs.apache.httpclient)
    implementation(libs.flyway.postgresql)
    runtimeOnly(libs.micrometer.prometheus)
    runtimeOnly(libs.postgresql)

    testImplementation(testFixtures(project(":nirnay-messaging")))
}

val experiment = "experiment"

tasks.test {
    useJUnitPlatform { excludeTags(experiment) }
    // One PostgreSQL and one Kafka at a time. Together they need more memory than Docker often has.
    mustRunAfter(":nirnay-messaging:test", ":nirnay-payouts:test")
    jvmArgs("-XX:TieredStopAtLevel=1")
    systemProperty("user.timezone", "UTC")
}

tasks.register<Test>("experiment") {
    description = "Runs E3 and E4 of docs/09 on a real PostgreSQL. Takes about two minutes."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags(experiment) }
    systemProperty("user.timezone", "UTC")
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}
