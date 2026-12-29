package ru.antikiller.app.killers

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult
import ru.antikiller.analyzer.killers.KillerBase
import java.io.File

val base: KillerBase = KillerBase.parse(File("src/main/assets/killers/base.json").readText())

/** Телефон с приложениями и, если нужно, со службой DuraSpeed. Команды выполняются по-настоящему, но на словаре. */
class FakePhone(vararg apps: Pair<String, PackageState>) : ShellExecutor {
    val packages = apps.toMap(HashMap())
    val settings = HashMap<String, String>()
    val changes = ArrayList<String>()

    /** `null`: службы нет. */
    var duraSpeed: Boolean? = null
    var screenOffClean = true

    /** Служба не слушается настроек, помогает только её экран. */
    var isDuraSpeedStubborn = false

    /** Приложения с отметкой «остановлено». */
    val stopped = HashSet<String>()

    /** Связь рвётся после выполнения меняющей команды. */
    var losesConnection = false

    /** Прошивка не разрешает менять приложения. */
    var refuses = false

    override suspend fun run(command: ShellCommand): ShellResult {
        val text = command.text
        val output = if (command.mutating) change(text) else read(text)
        if (command.mutating && losesConnection) throw ShellException.ConnectionLost(null, outcomeUnknown = true)
        return ShellResult(if (output == null) 1 else 0, output.orEmpty(), "")
    }

    override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit) = error("not used")

    private fun read(text: String): String? {
        LIST.matchEntire(text)?.let { match ->
            val (option, name) = match.destructured
            val wanted = when (option.trim()) {
                "-d" -> setOf(PackageState.DISABLED)
                "-u" -> setOf(PackageState.ENABLED, PackageState.DISABLED, PackageState.REMOVED)
                else -> setOf(PackageState.ENABLED, PackageState.DISABLED)
            }
            // Настоящая команда ищет по части имени.
            return packages.filter { name in it.key && it.value in wanted }.keys.joinToString("") { "package:$it\n" }
        }
        return when {
            text == "service check duraspeed" -> "Service duraspeed: ${if (duraSpeed == null) "not found" else "found"}\n"
            text.startsWith("settings get --user 0 ") -> settings[text.removePrefix("settings get --user 0 ").replace(' ', '/')] ?: "null\n"
            text.startsWith("dumpsys package ") -> text.removePrefix("dumpsys package ").let { name ->
                "Packages:\n  Package [$name] (1a2b):\n    User 0: installed=true stopped=${name in stopped} enabled=1\n    User 10: installed=true stopped=true enabled=0\n"
            }
            text == "dumpsys duraspeed status" -> duraSpeed?.let { "DuraSpeed enabled: $it" }
            text == "dumpsys duraspeed config" ->
                "PlatformWhitelist: [com.android.phone, com.mediatek.ims]\nAppWhitelist:\n  com.whatsapp\n  ru.oneme.app\nScreenOffClean: $screenOffClean\n"
            else -> null
        }
    }

    private fun change(text: String): String? {
        changes += text
        if (refuses) return "java.lang.SecurityException: Shell cannot change component state"
        val name = text.substringAfterLast(' ')
        when {
            text.startsWith("pm disable-user --user 0 ") -> if (packages[name] == PackageState.ENABLED) packages[name] = PackageState.DISABLED
            text.startsWith("pm uninstall -k --user 0 ") -> packages[name] = PackageState.REMOVED
            text.startsWith("cmd package install-existing --user 0 ") -> packages[name] = PackageState.DISABLED
            text.startsWith("pm enable --user 0 ") -> if (packages[name] == PackageState.DISABLED) packages[name] = PackageState.ENABLED
            text.startsWith("settings put --user 0 ") -> {
                val (table, key, value) = text.removePrefix("settings put --user 0 ").split(' ')
                settings["$table/$key"] = value.trim('\'')
                if (key == "setting.duraspeed.enabled" && !isDuraSpeedStubborn && duraSpeed != null) duraSpeed = value.trim('\'') != "0"
            }
            text.startsWith("settings delete --user 0 ") -> settings -= text.removePrefix("settings delete --user 0 ").replace(' ', '/')
            text.startsWith("am force-stop --user 0 ") -> stopped += name
            text.startsWith("cmd package unstop --user 0 ") -> stopped -= name
            text.startsWith("dumpsys duraspeed screenoffclean ") -> screenOffClean = name.toBoolean()
            else -> return null
        }
        return "Success"
    }

    private companion object {
        val LIST = Regex("""pm list packages( -[du])? --user 0 (\S+)""")
    }
}
