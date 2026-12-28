package ru.antikiller.adb.system

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult

/** Телефон, который отвечает по списку. Незнакомая команда ничего не печатает. */
class FakeShell(private val answer: (String) -> String?) : ShellExecutor {
    val commands = ArrayList<ShellCommand>()

    override suspend fun run(command: ShellCommand): ShellResult {
        commands += command
        val output = answer(command.text)
        return ShellResult(if (output == null) 1 else 0, output.orEmpty(), "")
    }

    override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit): ShellResult {
        val result = run(command)
        result.stdout.lineSequence().forEach(onLine)
        return result.copy(stdout = "")
    }
}
