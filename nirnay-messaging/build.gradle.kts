// What travels between the two services, and how it gets there without being lost (docs/05, ADR-010).

plugins {
    id("nirnay.java-conventions")
    `java-library`
    `java-test-fixtures`
}

dependencies {
    api(platform(libs.spring.boot.bom))
    api(libs.spring.boot.jdbc)
    api(libs.spring.boot.kafka)
    api(libs.micrometer.core)
    implementation(libs.jackson.databind)
    constraints {
        api(libs.lz4) { because("Kafka brings a version with known holes (GHSA-mcr4-qmvw-px4g)") }
        api(libs.snappy) { because("Kafka brings a version with known holes (GHSA-gwq9-9ffj-mvrv)") }
    }

    testFixturesCompileOnly(libs.jspecify)
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(platform(libs.spring.boot.bom))
    testFixturesApi(libs.awaitility)
    testFixturesApi(libs.postgresql)
    testFixturesApi(libs.spring.boot.jdbc)
    testFixturesApi(libs.spring.boot.kafka)
    testFixturesApi(libs.spring.boot.test)
    testFixturesApi(libs.testcontainers.kafka)
    testFixturesApi(libs.testcontainers.postgresql)
}

tasks.test {
    systemProperty("user.timezone", "UTC")
}
