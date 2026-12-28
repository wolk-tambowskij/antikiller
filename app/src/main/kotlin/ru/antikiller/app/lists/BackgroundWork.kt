package ru.antikiller.app.lists

import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.changeState

/** Разрешение работать в фоне (`appops`): вместе с исключением батареи это и есть «Без ограничений» в настройках Android. */
class BackgroundWork(private val shell: ShellExecutor, private val user: Int) {
    private var operation: String? = null

    /** @return режим вроде `allow`, `ignore` или `default`; `null`: телефон не ответил */
    suspend fun mode(packageName: String): String? {
        val name = PackageName.of(packageName)
        for (candidate in listOfNotNull(operation).ifEmpty { OPERATIONS }) {
            val result = shell.run(ShellCommand.read("cmd appops get --user $user $name $candidate"))
            if ("Unknown operation" in result.allOutput) continue
            operation = candidate
            return if (result.exitCode == 0) parse(result.stdout, candidate) else null
        }
        return null
    }

    /** @return стал ли режим таким */
    suspend fun set(packageName: String, mode: String): Boolean {
        require(MODE.matches(mode)) { "bad mode" }
        val before = mode(packageName) ?: return false
        if (before == mode) return true
        shell.changeState("cmd appops set --user $user ${PackageName.of(packageName)} $operation $mode")
        val after = mode(packageName)
        // Android 8 стирает запись, которая совпала с обычным режимом: значит, обычный режим и есть «разрешено».
        return after == mode || (mode == ALLOW && after == DEFAULT)
    }

    companion object {
        const val ALLOW = "allow"

        /** Отдельной записи о приложении нет. */
        const val DEFAULT = "default"

        /** На Android 8 есть только вторая. */
        private val OPERATIONS = listOf("RUN_ANY_IN_BACKGROUND", "RUN_IN_BACKGROUND")
        private val MODE = Regex("[a-z]{3,16}")

        /** Режим всего uid (`Uid mode: …`) не относится к отдельному приложению. */
        fun parse(output: String, operation: String): String =
            output.lineSequence().map { it.trim() }.filterNot { it.startsWith("Uid mode") }
                .firstNotNullOfOrNull { Regex("""\b$operation: ([a-z]+)""").find(it) }?.groupValues?.get(1) ?: DEFAULT
    }
}
