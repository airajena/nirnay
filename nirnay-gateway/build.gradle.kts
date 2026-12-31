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
    implementation(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(testFixtures(project(":nirnay-messaging")))
}

tasks.test {
    // One PostgreSQL and one Kafka at a time. Together they need more memory than Docker often has.
    mustRunAfter(":nirnay-messaging:test", ":nirnay-payouts:test")
    jvmArgs("-XX:TieredStopAtLevel=1")
    systemProperty("user.timezone", "UTC")
}
