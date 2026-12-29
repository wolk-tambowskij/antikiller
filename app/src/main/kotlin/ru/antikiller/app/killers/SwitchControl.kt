package ru.antikiller.app.killers

import kotlinx.serialization.Serializable
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.SettingKey
import ru.antikiller.adb.system.changeState
import ru.antikiller.adb.system.getSetting
import ru.antikiller.adb.system.putSetting
import ru.antikiller.analyzer.killers.KillerSwitch
import ru.antikiller.analyzer.killers.SwitchCheck
import ru.antikiller.analyzer.killers.SwitchSetting

enum class SwitchState {
    OFF,
    ON,

    /** Телефон не ответил так, чтобы это было понятно. */
    UNKNOWN,
}

/** Каким механизм был до нас. */
@Serializable
data class SwitchBackup(
    /** Настройка → значение; `null`: не была задана. */
    val settings: Map<String, String?>,
    /** Команда → её вывод. */
    val outputs: Map<String, String>,
)

/** Вывод вида «имя: значение», где длинное значение может продолжаться на следующих строках. */
class KeyedDump private constructor(private val values: Map<String, String>) {

    operator fun contains(key: String) = key.lowercase() in values

    fun flag(key: String): Boolean? = values[key.lowercase()]?.let(::flagOf)

    /** Имена пакетов из списка. */
    fun packages(key: String): List<String> = values[key.lowercase()].orEmpty().split(SEPARATORS).filter { PACKAGE.matches(it) }.distinct()

    /** Всё, что похоже на имена, даже без точки: `android` это тоже пакет. */
    fun names(key: String): List<String> = values[key.lowercase()].orEmpty().split(SEPARATORS).filter { PackageName.parse(it) != null }.distinct()

    companion object {
        private val LINE = Regex("""\s*([A-Za-z][\w ]*?)\s*[:=]\s*(.*)""")
        private val SEPARATORS = Regex("""[\s,;\[\]{}"]+""")
        private val PACKAGE = Regex("""[A-Za-z]\w*(\.[A-Za-z]\w*)+""")
        private val FLAG = Regex("""\b(true|false)\b""", RegexOption.IGNORE_CASE)

        fun parse(output: String): KeyedDump {
            val values = LinkedHashMap<String, String>()
            var key: String? = null
            for (line in output.lineSequence()) {
                val match = LINE.matchEntire(line)
                if (match != null) {
                    key = match.groupValues[1].lowercase()
                    values.putIfAbsent(key, match.groupValues[2])
                } else {
                    key?.let { values[it] = values[it] + "\n" + line }
                }
            }
            return KeyedDump(values)
        }

        /** `null`, если ответа нет или он противоречит сам себе. */
        fun flagOf(text: String): Boolean? =
            FLAG.findAll(text).map { it.value.lowercase() == "true" }.toSet().singleOrNull()
    }
}

/** Выключает механизм, который работает отдельно от своего приложения, например DuraSpeed. */
class SwitchControl(private val shell: ShellExecutor, private val user: Int) {

    suspend fun hasService(switch: KillerSwitch): Boolean =
        shell.run(ShellCommand.read("service check ${switch.service}")).stdout.let { "found" in it && "not found" !in it }

    /** Что говорит сама служба. Первая проверка главная, остальные могут только возразить ей. */
    suspend fun state(switch: KillerSwitch): SwitchState {
        if (switch.checks.isEmpty() || !hasService(switch)) return SwitchState.UNKNOWN
        val answers = switch.checks.map { flag(it, read(it.read)) }
        return when {
            true in answers -> SwitchState.ON
            answers.first() == false -> SwitchState.OFF
            else -> SwitchState.UNKNOWN
        }
    }

    /** Служба, а если она молчит, то настройки: они могут только подтвердить, что механизм выключен. */
    suspend fun orSettings(state: SwitchState, switch: KillerSwitch): SwitchState =
        if (state == SwitchState.UNKNOWN && isOffInSettings(switch)) SwitchState.OFF else state

    /** Запасная проверка, когда служба не отвечает: значения настроек, которые меняет её переключатель. */
    suspend fun isOffInSettings(switch: KillerSwitch): Boolean {
        val values = switch.settings.map { it to shell.getSetting(user, it.toKey()) }
        return values.any { (_, value) -> value != null } && values.all { (setting, value) -> value == null || value == setting.off }
    }

    suspend fun backup(switch: KillerSwitch) = SwitchBackup(
        settings = switch.settings.associate { it.id to shell.getSetting(user, it.toKey()) },
        outputs = switch.backup.associateWith { read(it).take(MAX_BACKUP) },
    )

    /** Выключает и возвращает то, что после этого прочитано. */
    suspend fun turnOff(switch: KillerSwitch): SwitchState {
        switch.settings.forEach { shell.putSetting(user, it.toKey(), it.off) }
        switch.commands.forEach { shell.changeState(it.off) }
        return state(switch)
    }

    /**
     * Включает и возвращает то, что после этого прочитано. Сначала возвращаются прежние значения, если
     * они известны; если с ними механизм не работает, записываются обычные.
     */
    suspend fun turnOn(switch: KillerSwitch, backup: SwitchBackup?): SwitchState {
        if (backup != null) restore(switch, backup)
        if (state(switch) != SwitchState.ON) switch.settings.forEach { shell.putSetting(user, it.toKey(), it.on) }
        return state(switch)
    }

    /** Возвращает сохранённые значения. @return всё ли прочитанное совпало с сохранённым */
    suspend fun restore(switch: KillerSwitch, backup: SwitchBackup): Boolean {
        val restored = switch.settings.filter { it.id in backup.settings }.map { shell.putSetting(user, it.toKey(), backup.settings[it.id]) }
        for (command in switch.commands) {
            // Включаем обратно только то, что было включено.
            if (backup.outputs[command.check.read]?.let { flag(command.check, it) } == true) shell.changeState(command.on)
        }
        return restored.all { it }
    }

    private fun flag(check: SwitchCheck, output: String): Boolean? {
        val key = check.key ?: return KeyedDump.flagOf(output)
        return KeyedDump.parse(output).flag(key)
    }

    private suspend fun read(command: String) = shell.run(ShellCommand.read(command)).stdout

    private fun SwitchSetting.toKey() = SettingKey(table.command, key)

    private companion object {
        const val MAX_BACKUP = 20_000
        val SwitchSetting.id get() = "${table.command}/$key"
    }
}
