package ru.antikiller.adb.connect

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor

/** Пользователь, который сейчас на экране. Для него выполняются все команды с `--user`. */
suspend fun ShellExecutor.currentUser(): Int? =
    parseCurrentUser(run(ShellCommand.read("am get-current-user")).stdout)

internal fun parseCurrentUser(output: String): Int? =
    output.lineSequence().mapNotNull { it.trim().toIntOrNull() }.firstOrNull { it >= 0 }
