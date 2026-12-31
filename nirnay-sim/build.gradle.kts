// Runs the rules against simulated banks in one thread, and compares them with simpler designs (docs/09, docs/10).

plugins {
    id("nirnay.java-conventions")
}

dependencies {
    implementation(project(":nirnay-core"))

    testImplementation(libs.archunit)
}
