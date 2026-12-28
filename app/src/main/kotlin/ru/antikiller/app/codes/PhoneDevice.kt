package ru.antikiller.app.codes

import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.runBlocking
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote
import ru.antikiller.analyzer.Device
import java.io.File
import java.io.IOException

/**
 * Настоящие свойства этого телефона. Часть из них Android приложениям не показывает; с подключением
 * они читаются через shell, без него честно считаются неизвестными.
 *
 * Все вызовы блокирующие: только для фонового потока.
 */
class PhoneDevice private constructor(
    private val packages: PackageManager,
    private val shell: ShellExecutor?,
    private val properties: Map<String, String>,
) : Device {

    private val readable = HashMap<String, Boolean>()
    private val contexts = HashMap<String, Boolean>()

    override fun property(name: String): String? = properties[name]

    override fun build(field: String): String? {
        val version = field.removePrefix("VERSION.")
        val owner = if (version == field) Build::class.java else Build.VERSION::class.java
        return runCatching { owner.getField(version).get(null)?.toString() }.getOrNull()
    }

    override fun isInstalled(packageName: String): Boolean =
        runCatching { packages.getApplicationInfo(packageName, 0) }.isSuccess

    /** Свойства разложены по файлам с метками SELinux: доступен файл — виден и ответ «не задано». */
    override fun isReadable(property: String): Boolean = readable.getOrPut(property) {
        val context = local("getprop", "-Z", property).trim()
        if (!CONTEXT.matches(context)) return@getOrPut false
        contexts.getOrPut(context) {
            val file = "/dev/__properties__/$context"
            File(file).canRead() || shell != null && testInShell(shell, file)
        }
    }

    private fun testInShell(shell: ShellExecutor, file: String): Boolean = try {
        runBlocking { shell.run(ShellCommand.read("[ -r ${shellQuote(file)} ]")) }.exitCode == 0
    } catch (_: ShellException) {
        false
    }

    companion object {
        private val CONTEXT = Regex("""u:object_r:\w+:s0""")
        private val LINE = Regex("""\[([^]]+)]: \[(.*)]""")

        /** @param shell готовое подключение или null */
        suspend fun read(packages: PackageManager, shell: ShellExecutor?): PhoneDevice {
            val own = parse(local("getprop"))
            val full = try {
                shell?.run(ShellCommand.read("getprop"))?.stdout?.let(::parse).orEmpty()
            } catch (_: ShellException) {
                emptyMap()
            }
            return PhoneDevice(packages, shell, own + full)
        }

        internal fun parse(output: String): Map<String, String> =
            output.lineSequence().mapNotNull { LINE.matchEntire(it.trimEnd()) }.associate { it.groupValues[1] to it.groupValues[2] }

        private fun local(vararg command: String): String = try {
            ProcessBuilder(*command).redirectErrorStream(true).start().inputStream.bufferedReader().use { it.readText() }
        } catch (_: IOException) {
            ""
        }
    }
}
