// What travels between the two services, and how it gets there without being lost (docs/05, ADR-010).

plugins {
    id("nirnay.java-conventions")
    `java-library`
}

dependencies {
    api(platform(libs.spring.boot.bom))
    api(libs.spring.boot.jdbc)
    api(libs.spring.boot.kafka)
    implementation(libs.jackson.databind)

    testImplementation(libs.postgresql)
    testImplementation(libs.testcontainers.postgresql)
}

tasks.test {
    systemProperty("user.timezone", "UTC")
}
