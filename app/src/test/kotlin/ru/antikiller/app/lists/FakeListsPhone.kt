package ru.antikiller.app.lists

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult

/** Телефон, у которого есть исключения батареи, настройки, файлы и разрешения работать в фоне. */
class FakeListsPhone(private val installed: Set<String> = emptySet()) : ShellExecutor {
    val battery = LinkedHashSet<String>()
    val settings = HashMap<String, String>()
    val files = HashMap<String, String>()
    val dumps = HashMap<String, String>()
    val modes = HashMap<String, String>()
    val changes = ArrayList<String>()

    /** На Android 8 этой операции нет, а обычный режим там не записывается. */
    var hasAnyInBackground = true

    /** На Android 8 удаление настройки не принимает `--user`. */
    var hasUserInDelete = true

    /** Связь рвётся после выполнения меняющей команды. */
    var losesConnection = false

    override suspend fun run(command: ShellCommand): ShellResult {
        val text = command.text
        val words = text.split(' ')
        if (command.mutating) changes += text
        val output = when {
            text == "dumpsys deviceidle whitelist" ->
                "system-excidle,com.android.shell,2000\nsystem,com.android.shell,2000\nsystem,com.vendor.push,10007\n" + battery.joinToString("") { "user,$it,10100\n" }
            text.startsWith("dumpsys deviceidle whitelist ") -> words.drop(3).joinToString("\n") { change ->
                val name = change.drop(1)
                when {
                    name !in installed -> "Unknown package: $name"
                    change[0] == '+' -> { battery += name; "Added: $name" }
                    else -> { battery -= name; "Removed: $name" }
                }
            }
            text.startsWith("settings get ") -> (settings[words.takeLast(2).joinToString("/")] ?: "null") + "\n"
            text.startsWith("settings delete --user") && !hasUserInDelete -> return ShellResult(255, "", "--user not supported for delete and list.\n")
            text.startsWith("settings delete ") -> { settings -= words.takeLast(2).joinToString("/"); "Deleted 1 rows" }
            text.startsWith("settings put ") -> { settings[words[4] + "/" + words[5]] = words.drop(6).joinToString(" ").trim('\''); "" }
            text.startsWith("cmd appops query-op ") -> dumps[text]
            text.startsWith("cmd appops ") -> appops(words) ?: return ShellResult(255, "", "Error: Unknown operation string: ${words[6]}")
            text.startsWith("cat ") -> files[words[1].trim('\'')]
            else -> dumps[text]
        }
        if (command.mutating && losesConnection) throw ShellException.ConnectionLost(null, outcomeUnknown = true)
        return ShellResult(if (output == null) 1 else 0, output.orEmpty(), "")
    }

    private fun appops(words: List<String>): String? {
        // Операции, у которых режим читает само приложение.
        if (words[5] == "--uid" || words[6].all { it.isDigit() }) {
            val (name, operation, mode) = words.takeLast(3)
            modes["$operation $name"] = mode
            return ""
        }
        val (name, operation) = words.drop(5)
        if (operation == "RUN_ANY_IN_BACKGROUND" && !hasAnyInBackground) return null
        if (words[2] == "set") { if (words[7] == "allow" && !hasAnyInBackground) modes -= name else modes[name] = words[7]; return "" }
        return modes[name]?.let { "Uid mode: $operation: foreground\n$operation: $it; time=+1h2m ago" } ?: "No operations.\nDefault mode: allow"
    }

    override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit) = error("not used")
}
