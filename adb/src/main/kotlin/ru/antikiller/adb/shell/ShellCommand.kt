package ru.antikiller.adb.shell

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Команда для shell телефона.
 *
 * [mutating] решает, что делать после обрыва связи: команду, которая только читает, можно
 * повторить, а меняющую нельзя, сначала нужно прочитать фактическое состояние. Поэтому
 * признак указывается всегда, через [read] или [change], а не угадывается по тексту.
 */
class ShellCommand private constructor(
    val text: String,
    val mutating: Boolean,
    val timeout: Duration,
) {
    init {
        require(text.isNotBlank()) { "empty command" }
        require('\u0000' !in text) { "NUL in command" }
    }

    override fun toString(): String = text

    companion object {
        val DEFAULT_TIMEOUT: Duration = 30.seconds

        fun read(text: String, timeout: Duration = DEFAULT_TIMEOUT) =
            ShellCommand(text, mutating = false, timeout = timeout)

        fun change(text: String, timeout: Duration = DEFAULT_TIMEOUT) =
            ShellCommand(text, mutating = true, timeout = timeout)
    }
}

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    /** Вывод не поместился в память и обрезан. Большие выводы читай через [ShellExecutor.stream]. */
    val truncated: Boolean = false,
) {
    val allOutput: String get() = if (stderr.isBlank()) stdout else if (stdout.isBlank()) stderr else "$stdout\n$stderr"

    /** Прошивка урезала права shell: команда дошла, но система её отклонила. */
    val isSecurityException: Boolean
        get() = "java.lang.SecurityException" in stdout || "java.lang.SecurityException" in stderr ||
            "Security exception" in stdout || "Security exception" in stderr
}
