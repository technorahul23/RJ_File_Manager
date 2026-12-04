import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

// app: the launcher. Starts the server, opens the browser, shows the tray icon.
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":server"))
    // Compiled against: the log text sanitiser plugs into it (Prompt 9).
    implementation(libs.logback.classic)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

application {
    mainClass.set("com.familyvault.web.app.MainKt")
    applicationName = "app"
}

tasks.test {
    useJUnitPlatform()
}

// Offline proof, parts (b) and (c): run on their own by the CI step
// "Prove the app has no internet access" (root task proveOffline).
val offlineTest by tasks.registering(Test::class) {
    group = "verification"
    description = "Starts the app and proves it listens only on 127.0.0.1 and connects nowhere else."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter { includeTestsMatching("com.familyvault.web.app.offline.*") }
    outputs.upToDateWhen { false }
    testLogging { events("passed", "failed"); showStandardStreams = true }
}

// ---------------------------------------------------------------------------------------------
// Windows packaging with jpackage (needs a full JDK 21 with jpackage, and WiX 3 for the .exe).
// ---------------------------------------------------------------------------------------------

val appName = "RJ File Manager"
val appVersion = project.version.toString()
val jpackageDir = layout.buildDirectory.dir("jpackage")
val launcher = javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }
fun jdkTool(name: String): String {
    val home = launcher.get().metadata.installationPath.asFile
    val exe = if (System.getProperty("os.name").lowercase().contains("windows")) "$name.exe" else name
    return home.resolve("bin").resolve(exe).absolutePath
}

/**
 * Java modules in the bundled runtime. java.net.http (Java's built-in web client) is left out on
 * purpose: the packaged app cannot load it at all (rule 1).
 */
val runtimeModules = listOf(
    "java.base", "java.desktop", "java.logging", "java.management", "java.naming", "java.sql",
    "java.xml", "jdk.unsupported", "jdk.crypto.ec", "jdk.zipfs", "jdk.charsets", "jdk.localedata",
    // Free memory of the PC, for the limit of the heavy-work lane.
    "jdk.management",
)

/**
 * ONNX Runtime (the optional grouping model, Prompt 6) ships one jar with its libraries for every
 * system plus Windows debug files. The app folder keeps only the Windows libraries, so the
 * installer does not carry Linux and Mac files it can never use.
 */
val slimOnnxRuntime by tasks.registering {
    group = "distribution"
    description = "Keeps only the Windows libraries in the installed ONNX Runtime jar."
    dependsOn(tasks.named("installDist"))
    val lib = layout.buildDirectory.dir("install/app/lib")
    doLast {
        val dropped = Regex("^ai/onnxruntime/native/(linux|osx)-[^/]+/.*|.*\\.pdb$")
        lib.get().asFile.listFiles { f -> f.name.startsWith("onnxruntime-") && f.name.endsWith(".jar") }?.forEach { jar ->
            val slim = File(jar.parentFile, jar.name + ".slim")
            ZipFile(jar).use { zip ->
                ZipOutputStream(slim.outputStream().buffered()).use { out ->
                    for (entry in zip.entries()) {
                        if (dropped.matches(entry.name)) continue
                        out.putNextEntry(ZipEntry(entry.name).apply { time = entry.time })
                        if (!entry.isDirectory) zip.getInputStream(entry).use { it.copyTo(out) }
                        out.closeEntry()
                    }
                }
            }
            if (!jar.delete() || !slim.renameTo(jar)) throw GradleException("Could not replace ${jar.name}")
            println("ONNX Runtime: ${jar.name} now ${jar.length() / (1024 * 1024)} MB (Windows libraries only).")
        }
    }
}

val packageAppImage by tasks.registering(Exec::class) {
    group = "distribution"
    description = "Builds the app folder with its own Java runtime (build/jpackage/RJ File Manager)."
    dependsOn(tasks.named("installDist"), slimOnnxRuntime)
    val input = layout.buildDirectory.dir("install/app/lib")
    inputs.dir(input)
    outputs.dir(jpackageDir)
    doFirst { delete(jpackageDir) }
    executable = jdkTool("jpackage")
    args(
        "--type", "app-image",
        "--name", appName,
        "--input", input.get().asFile.absolutePath,
        "--main-jar", "app-$appVersion.jar",
        "--main-class", application.mainClass.get(),
        "--app-version", appVersion,
        "--vendor", appName,
        "--description", "Finds, reads and sorts your files. Works offline.",
        "--add-modules", runtimeModules.joinToString(","),
        "--jlink-options", "--strip-debug --no-header-files --no-man-pages",
        "--java-options", "-Xmx2g -Dfile.encoding=UTF-8 -XX:+ErrorFileToStderr -XX:-CreateCoredumpOnCrash",
        "--dest", jpackageDir.get().asFile.absolutePath,
    )
}

/**
 * Prompt 10: the Windows installer is an .msi. Start-menu entry ("RJ File Manager" group) and a
 * desktop shortcut; installed for this Windows user only (no administrator needed). The
 * installer file is jpackage's own with one addition (src/packaging/windows/main.wxs): when the
 * app is removed, it asks whether to remove the owner's data, which is kept unless ticked.
 * "Start with Windows" is a switch in the app's Settings, off until the owner turns it on.
 */
val packageInstaller by tasks.registering(Exec::class) {
    group = "distribution"
    description = "Builds the Windows installer (.msi) from the app folder."
    dependsOn(packageAppImage)
    val dest = layout.buildDirectory.dir("installer")
    val resources = layout.projectDirectory.dir("src/packaging/windows")
    inputs.dir(resources)
    outputs.dir(dest)
    doFirst { delete(dest) }
    executable = jdkTool("jpackage")
    args(
        "--type", "msi",
        "--resource-dir", resources.asFile.absolutePath,
        "--app-image", jpackageDir.get().dir(appName).asFile.absolutePath,
        "--name", appName,
        "--app-version", appVersion,
        "--vendor", appName,
        "--description", "Finds, reads and sorts your files. Works offline.",
        "--win-menu",
        "--win-menu-group", appName,
        "--win-shortcut",
        "--win-per-user-install",
        // Fixed id, so a newer installer replaces the older version instead of adding a second one.
        "--win-upgrade-uuid", "7f1c2a9e-5b3d-4e8a-9c61-2d0b4f6a8e13",
        "--dest", dest.get().asFile.absolutePath,
    )
}
