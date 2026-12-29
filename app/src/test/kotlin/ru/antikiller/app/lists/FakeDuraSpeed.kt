package ru.antikiller.app.lists

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult

/** Служба DuraSpeed, какой её описал код с телефона владельца. */
class FakeDuraSpeed(
    /** Принимает ли служба вызов метода от shell. */
    private val hasMethod: Boolean = true,
    /** Команда добавляет в список системных приложений. */
    private val addsToSystem: Boolean = false,
    private val hasCommand: Boolean = true,
) : ShellExecutor {
    val apps = LinkedHashSet(listOf("com.google.android.dialer"))
    val system = LinkedHashSet(listOf("com.android.phone", "com.vendor.gone"))
    val changes = ArrayList<String>()
    var losesConnection = false

    override suspend fun run(command: ShellCommand): ShellResult {
        val text = command.text
        if (command.mutating) changes += text
        val output = when {
            text == "dumpsys duraspeed config" -> "PlatformWhitelist: [${system.joinToString()}]\nAppWhitelist: [${apps.joinToString()}]\nScreenOffClean: true\n"
            text.startsWith("$CALL ") -> {
                if (hasMethod) { apps.clear(); apps += text.removePrefix("$CALL ").split(' ') }
                "setAppWhitelist: done"
            }
            text.startsWith("dumpsys duraspeed addwhitelist ") -> {
                if (hasCommand) (if (addsToSystem) system else apps) += text.split(' ').drop(3)
                ""
            }
            else -> error("unexpected: $text")
        }
        if (command.mutating && losesConnection) throw ShellException.ConnectionLost(null, outcomeUnknown = true)
        return ShellResult(0, output, "")
    }

    override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit) = error("not used")

    companion object {
        const val CALL = "call"
    }
}
