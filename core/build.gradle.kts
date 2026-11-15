// core: pure Kotlin. No UI, no server, no network. Holds the logic copied from the Android
// Family Vault app (docs/REUSE_MAP.md).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(21) }

dependencies {
    // Android ships org.json; on the JVM it is a library.
    api(libs.org.json)
    // PDFBox 3 replaces PdfBox-Android (com.tom_roush.pdfbox).
    api(libs.pdfbox)
    // Old .xls files, as on Android. Its old log4j 1.2 and junit dependencies are left out.
    implementation(libs.jxl) {
        exclude(group = "log4j")
        exclude(group = "junit")
    }
    // XmlPullParser for SheetReader (Android has it built in).
    implementation(libs.kxml2)
    // Windows DPAPI for DpapiBox (replaces the Android Keystore).
    implementation(libs.jna.platform)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test { useJUnitPlatform() }
