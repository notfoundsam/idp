package idp.worker.handlers

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

/** The lines of `idp.security` logged while it is open. */
internal class SecurityEvents : AutoCloseable {
    private val logger = LoggerFactory.getLogger("idp.security") as Logger
    private val appender = ListAppender<ILoggingEvent>().also { it.start() }

    init {
        logger.addAppender(appender)
    }

    val lines: List<String>
        get() = appender.list.toList().map { it.formattedMessage }

    override fun close() {
        logger.detachAppender(appender)
    }
}
