package com.familyvault.web.core

/**
 * One Diagnostics self-test. Results hold counts only: never a file name, path, document text
 * or number from a document (rule 5).
 */
interface SelfTest {
    /** Stable id; the web app maps it to a plain-English label in its strings file. */
    val id: String
    fun run(): SelfTestResult
}

data class SelfTestResult(
    val id: String,
    val passed: Boolean,
    /** What was counted, e.g. folders found. */
    val count: Long,
    /** What the count should reach, when that makes sense. */
    val expected: Long? = null,
)

class SelfTestRunner(private val tests: List<SelfTest>) {
    fun runAll(): List<SelfTestResult> = tests.map { test ->
        try {
            test.run()
        } catch (e: Exception) {
            // The error text is not shown or stored: it could contain a path (rule 5).
            SelfTestResult(test.id, passed = false, count = 0)
        }
    }
}

/** A self-test built from a lambda. */
fun selfTest(id: String, block: () -> SelfTestResult): SelfTest = object : SelfTest {
    override val id = id
    override fun run() = block()
}

/** Self-tests that need only the core module. */
object CoreSelfTests {
    fun appFolders(paths: AppPaths) = selfTest("appFolders") {
        val n = paths.existingFolderCount().toLong()
        val total = paths.folders.size.toLong()
        SelfTestResult("appFolders", n == total, n, total)
    }

    fun tokenStrength(token: SessionToken) = selfTest("tokenStrength") {
        SelfTestResult("tokenStrength", token.bits >= 256, token.bits.toLong(), 256)
    }

    fun javaVersion() = selfTest("javaVersion") {
        val v = Runtime.version().feature().toLong()
        SelfTestResult("javaVersion", v >= 21, v, 21)
    }

    /** Class names of HTTP clients and analytics libraries that must not be loadable. */
    // offline-proof:deny-list-start (names only; nothing here is used)
    val forbiddenClasses = listOf(
        "okhttp3.OkHttpClient",
        "com.squareup.okhttp.OkHttpClient",
        "org.apache.http.client.HttpClient",
        "org.apache.hc.client5.http.classic.HttpClient",
        "io.ktor.client.HttpClient",
        "retrofit2.Retrofit",
        "io.sentry.Sentry",
        "com.google.firebase.FirebaseApp",
        "com.mixpanel.mixpanelapi.MixpanelAPI",
        "io.opentelemetry.api.OpenTelemetry",
    )
    // offline-proof:deny-list-end

    fun noInternetLibraries(loader: ClassLoader = CoreSelfTests::class.java.classLoader) =
        selfTest("noInternetLibraries") {
            val found = forbiddenClasses.count { name ->
                try {
                    Class.forName(name, false, loader)
                    true
                } catch (_: ClassNotFoundException) {
                    false
                } catch (_: LinkageError) {
                    true
                }
            }.toLong()
            SelfTestResult("noInternetLibraries", found == 0L, found, 0)
        }
}
