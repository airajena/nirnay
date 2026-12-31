// Several simulated banks behind one HTTP API (docs/10). It stands for an outside company, so nothing depends on it.

plugins {
    id("nirnay.java-conventions")
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(project(":nirnay-sim"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.actuator)
    implementation(libs.spring.boot.webmvc)

    testImplementation(libs.awaitility)
    testImplementation(libs.spring.boot.test)
}

tasks.test {
    jvmArgs("-XX:TieredStopAtLevel=1")
}
