plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.allopen")
    id("org.jetbrains.kotlin.plugin.jpa")
    id("com.google.devtools.ksp")
    id("com.gradleup.shadow")
    id("io.micronaut.application")
    id("io.micronaut.aot")
}

version = "0.1"
group = "com.secman"

val kotlinVersion = property("kotlinVersion")
repositories {
    mavenCentral()
	google()
}

dependencies {
    // Shared CrowdStrike Module
    implementation(project(":shared"))
    
    // Micronaut Core
    implementation("io.micronaut:micronaut-http-client")
    implementation("io.micronaut:micronaut-http-server-netty")
    implementation("io.micronaut:micronaut-jackson-databind")
    implementation("io.micronaut.kotlin:micronaut-kotlin-runtime")
    implementation("io.micronaut.kotlin:micronaut-kotlin-extension-functions")
    implementation("io.micronaut:micronaut-retry")
    implementation("io.micronaut.cache:micronaut-cache-caffeine")

    // Database
    implementation("io.micronaut.data:micronaut-data-hibernate-jpa:5.2.5")
    implementation("io.micronaut.sql:micronaut-hibernate-jpa:7.2.1")
    implementation("io.micronaut.sql:micronaut-jdbc-hikari:7.2.1")
    runtimeOnly("org.mariadb.jdbc:mariadb-java-client:4.0.0")

	implementation("io.micronaut.flyway:micronaut-flyway:8.1.1")
	runtimeOnly("org.flywaydb:flyway-core:13.15.0")
	runtimeOnly("org.flywaydb:flyway-mysql:13.15.0")

    // Security
    implementation("io.micronaut.security:micronaut-security-jwt:5.5.4")
    implementation("io.micronaut.security:micronaut-security-oauth2:5.5.4")

    // WebAuthn/Passkey support
    implementation("com.webauthn4j:webauthn4j-core:0.32.1.RELEASE")
    implementation("com.webauthn4j:webauthn4j-metadata:0.32.1.RELEASE")

    // Validation
    implementation("io.micronaut.validation:micronaut-validation")
    implementation("jakarta.validation:jakarta.validation-api")

    // XSS Prevention - Feature 047
    implementation("com.googlecode.owasp-java-html-sanitizer:owasp-java-html-sanitizer:20261230.1")

    // Email
    implementation("io.micronaut.email:micronaut-email-javamail:3.2.0")
    implementation("org.eclipse.angus:angus-mail:2.0.5")

    // Email templates (Thymeleaf) - Feature 035
    implementation("io.micronaut.views:micronaut-views-thymeleaf")
    implementation("org.thymeleaf:thymeleaf:3.1.8.RELEASE")

    constraints {
        implementation("ognl:ognl:3.4.19") {
            because("Fix CVE-2026-113730 in Thymeleaf's transitive expression evaluator")
        }
    }

    // Serialization
    implementation("io.micronaut.serde:micronaut-serde-jackson:3.2.6")
    
    // Kotlin
    implementation("org.jetbrains.kotlin:kotlin-reflect:${kotlinVersion}")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:${kotlinVersion}")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor:1.11.0")

    // MCP (Model Context Protocol) Dependencies
    // Note: Using JSON-RPC and reactive streams for MCP implementation
    // Explicit version: the Micronaut platform BOM manages the Jackson 3 coordinate
    // (tools.jackson.module), not this Jackson 2 one. It previously resolved only via a
    // transitive jackson-bom that micronaut-micrometer-bom 6.0.1 dropped.
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.23.1")
    // Same story as the Kotlin module above: the dropped jackson-bom took the Java 8
    // time module with it, so every plain ObjectMapper lost Instant support. Without it
    // findAndRegisterModules() finds nothing and Instant fields fail to serialize.
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.23.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("io.micronaut.reactor:micronaut-reactor")
    implementation("io.micronaut.reactor:micronaut-reactor-http-client")
    
    // Logging
    runtimeOnly("ch.qos.logback:logback-classic:1.6.10")
    // Bridge Log4j to Logback (required for Apache POI)
    runtimeOnly("org.apache.logging.log4j:log4j-to-slf4j:2.26.1")
    // Logstash encoder for JSON logging (Feature 046)
    implementation("net.logstash.logback:logstash-logback-encoder:9.0")
    // Conditional logging support (Janino) - for SECMAN_LOGGING env var
    implementation("org.codehaus.janino:janino:3.1.12")
    
    // YAML configuration support
    runtimeOnly("org.yaml:snakeyaml:2.7")
    
    // Password encoding
    implementation("org.springframework.security:spring-security-crypto:7.2.1")
    implementation("org.springframework:spring-core:7.1.1")
    implementation("commons-logging:commons-logging:1.4.0")
    
    // Document generation (Apache POI)
    implementation("org.apache.poi:poi-ooxml:6.0.1")
    implementation("org.apache.poi:poi-scratchpad:6.0.1")

    // CSV parsing (Apache Commons CSV) - Feature 016
    implementation("org.apache.commons:commons-csv:1.14.1")

    // IP address parsing (Apache Commons Net) - Feature 020
    implementation("commons-net:commons-net:3.13.0")

    // HTML processing for email
    implementation("org.jsoup:jsoup:1.24.1")
    
    // KSP
    ksp("io.micronaut:micronaut-http-validation")
    ksp("io.micronaut.data:micronaut-data-processor")
    ksp("io.micronaut.serde:micronaut-serde-processor")

    // Test dependencies - Feature 056
    kspTest("io.micronaut:micronaut-inject-java")
    testImplementation("org.junit.jupiter:junit-jupiter-api:6.1.3")
    testImplementation("org.junit.jupiter:junit-jupiter-engine:6.1.3")
    testImplementation("org.junit.jupiter:junit-jupiter-params:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
    testImplementation("io.micronaut.test:micronaut-test-junit5:5.2.0")
    testImplementation("io.mockk:mockk:1.14.13")
    // Tests assert on log output via Logback's ListAppender; main code stays
    // slf4j-only (logback-classic is runtimeOnly above).
    testImplementation("ch.qos.logback:logback-classic:1.6.10")
    testImplementation("org.assertj:assertj-core:3.27.7")
}

application {
    mainClass.set("com.secman.ApplicationKt")
    // Bound the dev heap to production's ballpark. `gradle run` forks a JVM with NO args
    // (org.gradle.jvmargs applies to the Gradle daemon, not the fork), so it inherited the
    // ergonomic default of ~1/4 of physical RAM — a multi-GB heap on a dev machine. That is
    // why the 2026-07-30 import OOM was invisible locally while killing a 1 GB container:
    // unbounded-query regressions simply cannot reproduce on an unbounded heap.
    //
    // Override for a one-off (e.g. profiling a large import) with:
    //   ./gradlew :backendng:run -PsecmanDevHeap=4g
    applicationDefaultJvmArgs = listOf(
        "-Xmx${providers.gradleProperty("secmanDevHeap").getOrElse("1g")}",
        "-Xms256m",
        "-XX:+HeapDumpOnOutOfMemoryError",
        "-XX:HeapDumpPath=build/secman-backend-oom.hprof",
        "-XX:+ExitOnOutOfMemoryError",
        // ProfilePictureService uses ImageIO/Graphics2D. Raster work needs no display, but pin
        // headless so a stray DISPLAY can never push the JVM onto a windowing toolkit.
        "-Djava.awt.headless=true"
    )
}

java {
    sourceCompatibility = JavaVersion.toVersion("25")
    targetCompatibility = JavaVersion.toVersion("25")
}

kotlin {
    jvmToolchain(25)
}

allOpen {
    annotation("io.micronaut.aop.Around")
    annotation("jakarta.inject.Singleton")
    annotation("jakarta.transaction.Transactional")
}

graalvmNative.toolchainDetection.set(false)
micronaut {
    version("5.2.10")
    runtime("netty")
    processing {
        incremental(true)
        annotations("com.secman.*")
    }
    aot {
        optimizeServiceLoading.set(false)
        convertYamlToJava.set(false)
        precomputeOperations.set(true)
        cacheEnvironment.set(true)
        optimizeClassLoading.set(true)
        deduceEnvironment.set(true)
        optimizeNetty.set(true)
    }
}

// Configure test task to use JUnit 5 platform - Feature 056
tasks.test {
    // Never run tests from a normal build (test sources still compile); only the isolated
    // test runner passes -Psecman.tests=true.
    enabled = providers.gradleProperty("secman.tests").orNull == "true"
    notCompatibleWithConfigurationCache("Isolated database credentials change on every test run")
    maxHeapSize = "1g"
    // Bound retained Micronaut/Hibernate and mocking state across the full suite.
    forkEvery = 25
    useJUnitPlatform()
    doFirst {
        val schema = System.getenv("SECMAN_TEST_ISOLATED_DB").orEmpty()
        val url = System.getenv("TEST_DB_URL").orEmpty()
        val dbUser = System.getenv("TEST_DB_USERNAME").orEmpty()
        require(Regex("secman_e2e_[a-f0-9]{16}").matches(schema) &&
            url == "jdbc:mariadb://127.0.0.1:3306/$schema" &&
            dbUser == schema &&
            System.getenv("DB_CONNECT") == url &&
            !System.getenv("SECMAN_TEST_OWNER_TOKEN").isNullOrBlank()) {
            "Backend tests require scripts/test/run-isolated-e2e.sh --database-only"
        }
    }
    if (System.getenv("MICRONAUT_ENVIRONMENTS").isNullOrBlank()) {
        environment("MICRONAUT_ENVIRONMENTS", "test")
    }
}

tasks.withType<Jar> {
    isZip64 = true
}

/**
 * Regenerates the example company Word template committed under
 * `src/main/resources/templates/`.
 *
 * The artefact is an opaque binary, so it is never hand-edited: change
 * `ExampleRequirementExportTemplateBuilder`, run this task, and commit the result. Run it from the
 * repository root with:
 *
 *     ./gradlew :backendng:generateExampleRequirementTemplate
 */
tasks.register<JavaExec>("generateExampleRequirementTemplate") {
    group = "build"
    description = "Regenerate the example company requirement-export Word template from its builder."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.secman.tools.GenerateExampleRequirementTemplateKt")
    args(
        layout.projectDirectory
            .file("src/main/resources/templates/secman-company-requirements-template.docx")
            .asFile.absolutePath
    )
}
