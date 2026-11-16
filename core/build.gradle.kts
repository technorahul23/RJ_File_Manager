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

    // --- The reader (Prompt 3) ---
    // Tika: the real file type from the bytes, and the text of Word (doc, docx), RTF, HTML,
    // TXT and mail (EML, MSG). Only the parser modules for those types are included.
    implementation(libs.tika.core)
    implementation(libs.tika.parser.microsoft) {
        // Access databases and Outlook PST archives are not in the spec's list of types.
        exclude(group = "com.healthmarketscience.jackcess")
        exclude(group = "com.pff", module = "java-libpst")
    }
    implementation(libs.tika.parser.mail)
    // POI: slides (ppt, pptx), and the synthetic sample files for the tests and Diagnostics.
    implementation(libs.poi)
    implementation(libs.poi.ooxml)
    implementation(libs.poi.scratchpad)
    // Tesseract (English and Hindi data are in src/main/resources/tessdata). Tess4J's own PDF
    // helpers are not used: pages are drawn with the PDFBox version pinned above.
    implementation(libs.tess4j) {
        exclude(group = "org.apache.pdfbox")
    }
    // Image formats beyond Java's own (WebP, more JPEG and TIFF kinds), and EXIF.
    implementation(libs.imageio.jpeg)
    implementation(libs.imageio.tiff)
    implementation(libs.imageio.webp)
    implementation(libs.metadata.extractor)

    // --- The duplicate finder (Prompt 5) ---
    // SQLite for the fingerprint cache (a file's hashes by path + size + modified time). The
    // cache holds no path and no text: the path is stored as a keyed hash (PrintCache).
    implementation(libs.sqlite.jdbc)

    // --- Grouping (Prompt 6) ---
    // ONNX Runtime, for the optional embedding model the owner chooses (a folder with model.onnx
    // and vocab.txt). Off until the owner adds one; the app never downloads a model.
    implementation(libs.onnxruntime)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    // A failed test shows its message and line in the GitHub build log (test data is made up).
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
