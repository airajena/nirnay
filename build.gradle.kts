// Loads the plugins once for all modules. Spotless shares a service between them and fails if each loads its own copy.

plugins {
    id("nirnay.java-conventions") apply false
    alias(libs.plugins.pitest) apply false
    alias(libs.plugins.spring.boot) apply false
}
