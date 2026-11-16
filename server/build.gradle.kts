// server: Ktor, bound to 127.0.0.1 only. Serves the built web app and the /api routes.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(21) }

val webDist by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    api(project(":core"))
    api(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.serialization.json)
    webDist(project(path = ":web", configuration = "webDist"))

    // Test only: Ktor's test host brings its in-memory test client. It never ships
    // (the offline proof checks the shipped runtime classpath).
    testImplementation(libs.ktor.server.test.host)
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

val writeVersion by tasks.registering {
    val out = layout.buildDirectory.dir("generated/version")
    val v = project.version.toString()
    inputs.property("version", v)
    outputs.dir(out)
    doLast {
        val f = out.get().file("familyvault-version.properties").asFile
        f.parentFile.mkdirs()
        f.writeText("version=$v\n")
    }
}

tasks.processResources {
    from(webDist) { into("static") }
    from(writeVersion)
}

tasks.test {
    useJUnitPlatform()
    // A failed test shows its message and line in the GitHub build log (test data is made up).
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    // Diagnostics really reads, sorts and searches made-up files; on GitHub's build machine that
    // takes longer than the coroutine test's usual 1 minute.
    systemProperty("kotlinx.coroutines.test.default_timeout", "5m")
}
