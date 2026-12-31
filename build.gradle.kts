import java.security.SecureRandom
import java.util.Base64

// Loads the plugins once for all modules. Spotless shares a service between them and fails if each loads its own copy.

plugins {
    id("nirnay.java-conventions") apply false
    alias(libs.plugins.pitest) apply false
    alias(libs.plugins.spring.boot) apply false
}

val createSecrets = tasks.register("createSecrets") {
    description = "Writes .env with random secrets, if there is none"
    val names = layout.projectDirectory.file(".env.example").asFile
    val secrets = layout.projectDirectory.file(".env").asFile
    onlyIf { !secrets.exists() }
    doLast {
        val random = SecureRandom()
        fun secret(): String {
            val bytes = ByteArray(32).also(random::nextBytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
        secrets.writeText(names.readLines().filterNot { it.startsWith("#") }.joinToString("\n", postfix = "\n") {
            it + secret()
        })
    }
}

val startServices = tasks.register<Exec>("startServices") {
    description = "Builds the images, starts everything and waits until it is healthy"
    dependsOn(createSecrets, ":nirnay-bank:bootJar", ":nirnay-gateway:bootJar", ":nirnay-payouts:bootJar")
    commandLine("docker", "compose", "up", "--build", "--detach", "--wait")
}

tasks.register<Exec>("start") {
    group = "application"
    description = "Starts the whole system in Docker, with simulated banks and something to try"
    dependsOn(startServices)
    commandLine("docker", "compose", "run", "--rm", "demo-data")
}
