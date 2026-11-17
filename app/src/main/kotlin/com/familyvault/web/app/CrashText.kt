package com.familyvault.web.app

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.pattern.ClassicConverter
import ch.qos.logback.classic.pattern.ThrowableHandlingConverter
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxy
import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import familyvault.core.CrashTextChecks
import familyvault.core.SafeText
import org.slf4j.LoggerFactory

/**
 * The crash and log text sanitiser (Prompt 9, rule 5): no path, no document text, no number
 * and no error message ever reaches the log file.
 *
 * - [SafeMessage] (`%fvmsg` in logback.xml) cleans every log line's text ([SafeText.clean]):
 *   a library's line could name a file.
 * - [SafeThrowable] (`%fvex`) writes an error as its class, a fixed error code and where it
 *   happened, never its message (an I/O error's message is the path it failed on). Without it,
 *   logback would add the full message and stack of every error by itself.
 * - [install] logs an error no code caught the same way, instead of Java printing it whole.
 */
object CrashText {
    private val log = LoggerFactory.getLogger("crash")

    @Volatile private var installed = false

    /** Every thread's last-resort handler: the error goes to the log, cleaned, and nowhere else. */
    fun install() {
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { log.error("An error stopped background work ({})", SafeText.clean(thread.name), e) }
        }
        installed = true
    }

    val isInstalled: Boolean get() = installed && Thread.getDefaultUncaughtExceptionHandler() != null

    /** `%fvmsg`: the line's text, cleaned. */
    class SafeMessage : ClassicConverter() {
        override fun convert(event: ILoggingEvent): String = SafeText.clean(event.formattedMessage)
    }

    /** `%fvex`: the error with no message, or nothing. */
    class SafeThrowable : ThrowableHandlingConverter() {
        override fun convert(event: ILoggingEvent): String {
            val proxy = event.throwableProxy as? ThrowableProxy ?: return ""
            return SafeText.trace(proxy.throwable)
        }
    }

    /**
     * Diagnostics "crashLogClean": the made-up error of [CrashTextChecks], with a made-up path in
     * the line itself, goes through both converters as a real log line would. Counts only.
     */
    fun check(): SelfTest = selfTest("crashLogClean") {
        val context = LoggerContext()
        val logger: Logger = context.getLogger("check")
        val event = LoggingEvent(
            Logger::class.java.name, logger, Level.ERROR,
            "Could not open {}", CrashTextChecks.sampleError(), arrayOf("C:\\Users\\Test Person\\Statements\\card 4111 1111 1111 1111.pdf")
        )
        val message = SafeMessage().convert(event)
        val error = SafeThrowable().convert(event)
        val pieces = listOf(message, error)
        val clean = pieces.count(CrashTextChecks::isClean)
        val ok = clean == pieces.size && error.contains("FileNotFoundException") && message.startsWith("Could not open") && isInstalled
        SelfTestResult("crashLogClean", ok, clean.toLong() + if (isInstalled) 1 else 0, pieces.size.toLong() + 1)
    }
}
