package ru.antikiller.adb.system

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote

/**
 * Сколько фоновых процессов разрешено держать. Настройки Android показывают только значения от 0 до 4, а
 * любое большее называют стандартным, поэтому верить можно только этому.
 */
data class ProcessLimit(
    /** Кем-то заданный лимит; `null`: действует заводской. */
    val override: Int?,
    /** Лимит, который действует сейчас. */
    val current: Int,
) {
    /** Лимит задан, но в меню «Для разработчиков» его не видно. */
    val isHidden: Boolean get() = override != null && override > MAX_VISIBLE

    companion object {
        private const val MAX_VISIBLE = 4
        private val OVERRIDE = Regex("""\bmOverrideMaxCachedProcesses=(-?\d+)""")
        private val CURRENT = Regex("""\bCUR_MAX_CACHED_PROCESSES=(\d+)""")

        /** @return `null`, если прошивка не показывает лимит */
        fun parse(output: String): ProcessLimit? {
            val current = CURRENT.find(output)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            return ProcessLimit(OVERRIDE.find(output)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it >= 0 }, current)
        }
    }
}

sealed interface LimitReset {
    /** Лимит снят: это прочитано у системы после команды. */
    data class Done(val limit: ProcessLimit) : LimitReset

    /** Команда выполнена, но лимит остался. */
    data class StillThere(val limit: ProcessLimit?, val answer: String) : LimitReset
}

/** Команда, которая запускает из [apk] программу [mainClass] от имени shell. */
fun ownProgram(apk: String, mainClass: String, vararg arguments: String): String =
    (listOf("CLASSPATH=${shellQuote(apk)} app_process /system/bin", shellQuote(mainClass)) + arguments.map(::shellQuote)).joinToString(" ")

class ProcessLimitControl(private val shell: ShellExecutor) {

    suspend fun read(): ProcessLimit? = ProcessLimit.parse(shell.run(ShellCommand.read("dumpsys activity settings")).stdout)

    /**
     * Команды `am` для этого нет, поэтому из [apk] запускается маленькая программа [mainClass], которая
     * от имени shell вызывает системный метод. Успехом считается прочитанное состояние.
     */
    suspend fun reset(apk: String, mainClass: String): LimitReset {
        val answer = try {
            shell.run(ShellCommand.change(ownProgram(apk, mainClass))).allOutput
        } catch (e: ShellException) {
            if (!e.outcomeUnknown) throw e
            e.message.orEmpty()
        }
        val limit = read()
        return if (limit != null && limit.override == null) LimitReset.Done(limit) else LimitReset.StillThere(limit, answer.trim())
    }
}
