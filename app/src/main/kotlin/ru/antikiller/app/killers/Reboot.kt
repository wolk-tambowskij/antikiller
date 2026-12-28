package ru.antikiller.app.killers

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor

/**
 * Первая команда завершает работу так же, как кнопка питания, но на Android 8 у shell нет на неё
 * права. Вторая разрешена везде.
 */
private val COMMANDS = listOf("svc power reboot", "reboot")

/** @return `null`, если перезагрузка началась: связь при этом рвётся, и это не ошибка */
internal suspend fun rebootPhone(shell: ShellExecutor): KillerOutcome? {
    var answer = ""
    for (command in COMMANDS) {
        val result = try {
            shell.run(ShellCommand.change(command))
        } catch (e: ShellException) {
            return if (e.outcomeUnknown) null else KillerOutcome.NoConnection
        }
        if (result.exitCode == 0) return null
        answer = result.allOutput.trim()
    }
    return KillerOutcome.NotRebooted(answer)
}
