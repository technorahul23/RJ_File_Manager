package com.familyvault.web.app

import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.joran.JoranConfigurator
import familyvault.core.CrashTextChecks
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

/** Prompt 9: the shipped log settings write a made-up error with none of its made-up data. */
class CrashTextTest {
    @Test
    fun `the app's own log file gets the kind of error and where, never its message`() {
        val dir = Files.createTempDirectory("fv-log-test")
        val context = LoggerContext()
        context.setMDCAdapter(ch.qos.logback.classic.util.LogbackMDCAdapter())
        context.putProperty("fv.logDir", dir.toString())
        JoranConfigurator().apply { setContext(context) }
            .doConfigure(CrashTextTest::class.java.classLoader.getResource("logback.xml")!!)
        val log = context.getLogger("check")
        log.error("Could not read {}", "C:\\Users\\Test Person\\Statements\\card 4111 1111 1111 1111.pdf", CrashTextChecks.sampleError())
        context.stop()
        val status = context.statusManager.copyOfStatusList.joinToString("\n")
        val file = dir.resolve("app.log")
        val text = if (Files.exists(file)) Files.readString(file) else ""
        assertTrue(text.contains("Could not read [path]"), "log: $text\nstatus: $status")
        assertTrue(text.contains("! FileNotFoundException"), text)
        assertTrue(text.contains("! caused by IOException (EACCES)"), text)
        assertTrue(CrashTextChecks.isClean(text), text)
    }

    @Test
    fun `the Diagnostics line passes once the app has started`() {
        val paths = com.familyvault.web.core.AppPaths(Files.createTempDirectory("fv-app-test").resolve("FamilyVaultWeb"))
        (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime.use {
            val r = CrashText.check().run()
            assertTrue(r.passed, "${r.count} of ${r.expected}")
        }
    }
}
