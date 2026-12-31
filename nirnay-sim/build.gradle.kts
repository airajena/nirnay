// Runs the rules against simulated banks in one thread, and compares them with simpler designs (docs/09, docs/10).

plugins {
    id("nirnay.java-conventions")
    `java-library`
}

dependencies {
    api(project(":nirnay-core"))

    testImplementation(libs.archunit)
}

fun simulationTask(name: String, main: String, about: String) = tasks.register<JavaExec>(name) {
    group = "simulation"
    description = about
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "io.github.airajena.nirnay.sim.$main"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    jvmArgs("-Dstdout.encoding=UTF-8")
}

simulationTask("simulate", "Simulate", "Checks the guarantees: --args=\"--seeds 100000\", or shows one run: --args=\"--seed 42 --bank C\"")
simulationTask("compare", "Compare", "Experiments E1 and E2: --args=\"--payouts 25000\"")
simulationTask("outage", "Outage", "Experiment E3")

// Every build runs a small number of seeds. More: ./gradlew :nirnay-sim:test -Dnirnay.seeds=100000
tasks.test {
    providers.systemProperty("nirnay.seeds").orNull?.let { systemProperty("nirnay.seeds", it) }
}
