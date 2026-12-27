package com.elvyn.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.util.UUID

interface Clock {
    fun nowMs(): Long
}

object SystemClock : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()
}

interface IdGenerator {
    fun newId(prefix: String = ""): String
}

object UuidIdGenerator : IdGenerator {
    override fun newId(prefix: String): String {
        val raw = UUID.randomUUID().toString()
        return if (prefix.isBlank()) raw else "${prefix}_$raw"
    }
}

interface DispatcherProvider {
    val main: CoroutineDispatcher
    val io: CoroutineDispatcher
    val default: CoroutineDispatcher
}

object DefaultDispatcherProvider : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Main
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
}

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

/**
 * Secret-safe logger interface. Implementations must never emit message bodies,
 * SQLCipher passphrases, encryption keys, or tokens.
 */
interface AppLogger {
    fun log(level: LogLevel, tag: String, message: String, throwable: Throwable? = null)
    fun d(tag: String, message: String) = log(LogLevel.DEBUG, tag, message)
    fun i(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun w(tag: String, message: String, throwable: Throwable? = null) = log(LogLevel.WARN, tag, message, throwable)
    fun e(tag: String, message: String, throwable: Throwable? = null) = log(LogLevel.ERROR, tag, message, throwable)
}

object SecretRedactor {
    private val patterns = listOf(
        Regex("(?i)(bearer\\s+)[A-Za-z0-9._\\-]{8,}"),
        Regex("(?i)(api[_-]?key|token|secret|password|passphrase)\\s*[:=]\\s*['\"]?[^\\s'\"]{4,}"),
        Regex("hf_[A-Za-z0-9]{16,}"),
        Regex("sk-[A-Za-z0-9]{16,}"),
    )

    fun redact(input: String): String {
        var out = input
        for (p in patterns) {
            out = p.replace(out) { m ->
                val prefix = if (m.groupValues.size > 1 && m.groupValues[1].isNotEmpty()) m.groupValues[1] else ""
                "${prefix}[REDACTED]"
            }
        }
        return out
    }
}

class ConsoleRedactingLogger(private val minLevel: LogLevel = LogLevel.INFO) : AppLogger {
    override fun log(level: LogLevel, tag: String, message: String, throwable: Throwable?) {
        if (level.ordinal < minLevel.ordinal) return
        val safeMsg = SecretRedactor.redact(message)
        val suffix = throwable?.let { " (${it::class.simpleName}: ${SecretRedactor.redact(it.message.orEmpty())})" }.orEmpty()
        println("[${level.name}] $tag: $safeMsg$suffix")
    }
}
