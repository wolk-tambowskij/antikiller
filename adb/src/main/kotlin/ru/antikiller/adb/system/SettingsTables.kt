package ru.antikiller.adb.system

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote

/** Настройка Android: таблица (`global`, `system`, `secure`) и имя. */
data class SettingKey(val table: String, val key: String) {
    init {
        require(table in TABLES) { "unknown settings table" }
        require(KEY.matches(key)) { "bad settings key" }
    }

    private companion object {
        val TABLES = setOf("global", "system", "secure")
        val KEY = Regex("""[\w.\-]{1,128}""")
    }
}

suspend fun ShellExecutor.getSetting(user: Int, setting: SettingKey): String? = getRawSetting(user, setting)?.ifEmpty { null }

/** В отличие от [getSetting], отличает пустую настройку от незаданной. */
suspend fun ShellExecutor.getRawSetting(user: Int, setting: SettingKey): String? {
    val result = run(ShellCommand.read("settings get --user $user ${setting.table} ${setting.key}"))
    return result.stdout.trim().takeIf { result.exitCode == 0 && it != "null" }
}

/** @param value `null`: удалить настройку. @return совпало ли прочитанное после команды значение */
suspend fun ShellExecutor.putSetting(user: Int, setting: SettingKey, value: String?): Boolean {
    if (value != null) {
        changeState("settings put --user $user ${setting.table} ${setting.key} ${shellQuote(value)}")
    } else {
        val answer = changeState("settings delete --user $user ${setting.table} ${setting.key}")
        // На старых Android удаление не принимает --user и ничего не делает. Без него речь об основном пользователе.
        if (user == 0 && NO_USER_IN_DELETE in answer) changeState("settings delete ${setting.table} ${setting.key}")
    }
    return getSetting(user, setting) == value
}

private const val NO_USER_IN_DELETE = "--user not supported"

/**
 * Меняющая команда. Если связь оборвалась, команда могла и выполниться: повторять её нельзя, что
 * получилось, вызывающий узнаёт, прочитав состояние.
 * @return ответ телефона
 */
suspend fun ShellExecutor.changeState(command: String): String = try {
    run(ShellCommand.change(command)).allOutput.trim()
} catch (e: ShellException) {
    if (!e.outcomeUnknown) throw e
    e.message.orEmpty()
}

private val PROPERTY = Regex("""[\w.\-]{1,128}""")

/** Свойство системы; `null`, если не задано. */
suspend fun ShellExecutor.getProperty(name: String): String? {
    require(PROPERTY.matches(name)) { "bad property name" }
    return run(ShellCommand.read("getprop $name")).stdout.trim().ifEmpty { null }
}

/** Свойства `persist.sys.*` разрешено менять только root. @return совпало ли прочитанное после команды значение */
suspend fun ShellExecutor.putProperty(name: String, value: String): Boolean {
    require(PROPERTY.matches(name)) { "bad property name" }
    changeState("setprop $name ${shellQuote(value)}")
    return getProperty(name) == value
}
