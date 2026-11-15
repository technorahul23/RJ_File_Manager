// Root build: shared settings and the offline proof (rule 1 in CLAUDE.md).

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

val versionCode: String = (findProperty("versionCode") as String?) ?: "0"

allprojects {
    group = "com.familyvault.web"
    version = "1.0.$versionCode"
}

// ---------------------------------------------------------------------------------------------
// Offline proof, part (a): no HTTP client or analytics library may ship, and our own code may
// not use one. Part (b) and (c) are tests in the app module (package ...app.offline).
// ---------------------------------------------------------------------------------------------

/** Maven coordinates (group or group:name prefix) that must never be in a shipped classpath. */
val forbiddenLibraries = listOf(
    // HTTP clients
    "com.squareup.okhttp", "com.squareup.okhttp3", "com.squareup.retrofit2",
    "org.apache.httpcomponents", "org.apache.httpcomponents.client5", "commons-httpclient",
    "io.ktor:ktor-client", "org.asynchttpclient", "org.eclipse.jetty:jetty-client",
    "org.eclipse.jetty.http2:http2-client", "com.google.http-client", "io.netty:netty-resolver-dns",
    "com.github.kittinunf.fuel", "org.springframework:spring-webflux", "io.vertx:vertx-web-client",
    // Analytics, crash reporting, telemetry
    "com.google.firebase", "com.google.android.gms", "com.google.analytics", "io.sentry",
    "com.segment", "com.mixpanel", "com.amplitude", "com.newrelic", "com.datadoghq",
    "io.opentelemetry", "com.microsoft.applicationinsights", "com.bugsnag", "io.honeycomb",
    "com.posthog", "io.prometheus",
)

/** Text that must not appear in our own main source code. */
val forbiddenSourcePatterns = listOf(
    "java.net.http", "HttpURLConnection", "HttpsURLConnection", "URLConnection",
    ".openConnection(", ".openStream(", "io.ktor.client", "okhttp", "org.apache.http",
)

/** npm packages that must not be in the web app. */
val forbiddenNpm = listOf(
    "axios", "@sentry/", "posthog", "mixpanel", "@segment/", "analytics", "amplitude",
    "@google-analytics", "react-ga", "gtag", "@datadog/", "newrelic", "@vercel/analytics",
    "web-vitals", "@fontsource", "google-fonts",
)

val checkNoInternetLibraries by tasks.registering {
    group = "verification"
    description = "Fails if a shipped dependency is an HTTP client or analytics library."
    notCompatibleWithConfigurationCache("Resolves configurations of all projects")
    doLast {
        val problems = mutableListOf<String>()
        var checked = 0
        subprojects.forEach { p ->
            val cfg = p.configurations.findByName("runtimeClasspath") ?: return@forEach
            cfg.incoming.resolutionResult.allComponents.forEach { c ->
                val id = c.moduleVersion ?: return@forEach
                checked++
                val coordinate = "${id.group}:${id.name}"
                if (forbiddenLibraries.any { coordinate == it || id.group == it || coordinate.startsWith(it) }) {
                    problems += "${p.name}: $coordinate"
                }
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException("Internet libraries found in shipped code:\n" + problems.joinToString("\n"))
        }
        println("Offline proof (a1): $checked shipped libraries checked, 0 HTTP client or analytics libraries.")
    }
}

val checkNoInternetInSource by tasks.registering {
    group = "verification"
    description = "Fails if our own main source code uses an HTTP client."
    doLast {
        val problems = mutableListOf<String>()
        var files = 0
        listOf("core", "server", "app").forEach { m ->
            fileTree("$m/src/main") { include("**/*.kt", "**/*.java") }.forEach { f ->
                files++
                // Lines between these two markers only name forbidden things (a deny-list);
                // they are reviewed by hand and skipped here. A block may hold at most 15 lines
                // and only quoted names, so real code cannot hide inside one.
                var denyListStart = -1
                f.readLines().forEachIndexed { i, line ->
                    if (line.contains("offline-proof:deny-list-start")) denyListStart = i
                    if (line.contains("offline-proof:deny-list-end")) denyListStart = -1
                    if (denyListStart >= 0) {
                        if (i - denyListStart > 15) problems += "${f.relativeTo(rootDir)}:${i + 1} deny-list block too long"
                        val code = line.replace(Regex("\"[^\"]*\""), "")
                        if (forbiddenSourcePatterns.any { code.contains(it) }) {
                            problems += "${f.relativeTo(rootDir)}:${i + 1} code inside a deny-list block"
                        }
                        return@forEachIndexed
                    }
                    forbiddenSourcePatterns.filter { line.contains(it) }.forEach {
                        problems += "${f.relativeTo(rootDir)}:${i + 1} uses $it"
                    }
                }
            }
        }
        val webSrc = fileTree("web/src") { include("**/*.ts", "**/*.tsx", "**/*.css") } +
            files("web/index.html")
        webSrc.forEach { f ->
            files++
            f.readLines().forEachIndexed { i, line ->
                // The web app may only talk to its own server: no absolute web addresses.
                if (Regex("""https?://""").containsMatchIn(line) && !line.contains("http://www.w3.org/")) {
                    problems += "${f.relativeTo(rootDir)}:${i + 1} contains a web address"
                }
            }
        }
        val lock = file("web/package-lock.json")
        if (lock.exists()) {
            val text = lock.readText()
            Regex(""""node_modules/([^"]+)"""").findAll(text).map { it.groupValues[1] }.forEach { pkg ->
                if (forbiddenNpm.any { pkg.contains(it) }) problems += "web package: $pkg"
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException("Internet access found in our code:\n" + problems.joinToString("\n"))
        }
        println("Offline proof (a2): $files source files checked, 0 uses of an HTTP client or web address.")
    }
}

tasks.register("proveOffline") {
    group = "verification"
    description = "Prove the app has no internet access (CLAUDE.md rule 1)."
    dependsOn(checkNoInternetLibraries, checkNoInternetInSource, ":app:offlineTest")
}
