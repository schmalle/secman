plugins {
    id("org.jetbrains.kotlin.jvm") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.allopen") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.jpa") version "2.5.0" apply false
    id("com.google.devtools.ksp") version "2.3.15" apply false
    id("io.micronaut.application") version "5.1.0" apply false
    id("io.micronaut.library") version "5.1.0" apply false
    id("io.micronaut.aot") version "5.1.0" apply false
    id("com.gradleup.shadow") version "9.6.1" apply false
}

subprojects {
    group = "com.secman"
    version = "0.1.0"

    repositories {
        mavenCentral()
    }
}

// Common dependency versions
ext {
    set("kotlinVersion", "2.5.0")
    set("micronautVersion", "5.2.10")
    set("jvmTarget", "25")
    set("picocliVersion", "4.7.7")
}
