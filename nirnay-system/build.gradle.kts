// Starts the real services as programs of their own, kills them at random, and compares the books with the bank.

plugins {
    id("nirnay.java-conventions")
}

dependencies {
    testImplementation(testFixtures(project(":nirnay-messaging")))
    testImplementation(libs.jackson.databind)
}

val systemTest = "system"
val loadTest = "load"

tasks.test {
    // Too slow for every build.
    useJUnitPlatform { excludeTags(systemTest, loadTest) }
}

/** The services as programs of their own, and a place for what they say. */
fun Test.startsTheServices(tag: String) {
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags(tag) }
    for (service in listOf("bank", "gateway", "payouts")) {
        val jar = rootProject.file("nirnay-$service/build/libs/nirnay-$service-$version.jar")
        dependsOn(":nirnay-$service:bootJar")
        inputs.file(jar)
        systemProperty("nirnay.jar.$service", jar.path)
    }
    val logs = layout.buildDirectory.dir("$tag-logs").get().asFile
    systemProperty("nirnay.logs", logs.path)
    doFirst { logs.deleteRecursively() }
    systemProperty("user.timezone", "UTC")
    testLogging { showStandardStreams = true }
    outputs.upToDateWhen { false }
}

tasks.register<Test>("systemTest") {
    description = "Runs the whole system under random kills: -Pruns=200 -Pseed=1"
    startsTheServices(systemTest)
    systemProperty("nirnay.runs", providers.gradleProperty("runs").getOrElse("10"))
    systemProperty("nirnay.seed", providers.gradleProperty("seed").getOrElse("1"))
    val alerts = rootProject.file("deploy/monitoring/alerts.yaml")
    inputs.file(alerts)
    systemProperty("nirnay.alerts", alerts.path)
}

tasks.register<Test>("loadTest") {
    description = "Finds out how many payouts per second one copy of each service accepts (E5)"
    startsTheServices(loadTest)
    systemProperty("nirnay.load.seconds", providers.gradleProperty("seconds").getOrElse("15"))
    systemProperty("nirnay.load.calls", providers.gradleProperty("calls").getOrElse("64"))
}
