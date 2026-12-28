package ru.antikiller.adb.connect

import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote

/** Прежнее значение срока ключа, чтобы его можно было вернуть. */
interface KeyExpiryBackup {
    /** Что-то было сохранено, значит, срок меняло это приложение. */
    val isSaved: Boolean

    /** `null`: до нас настройка не была задана. */
    val previous: Long?
    fun save(previous: Long?)
    fun clear()
}

/**
 * Делает сопряжение постоянным: право самому включать отладку по Wi-Fi и отмена срока, после
 * которого Android забывает неиспользуемый ключ. Успехом считается прочитанное состояние, а не
 * код возврата.
 */
class PersistentBinding(
    private val shell: ShellExecutor,
    private val app: PackageName,
    private val userId: Int,
    private val backup: KeyExpiryBackup,
    private val hasSecureSettings: () -> Boolean,
) {
    /** `true`, если право WRITE_SECURE_SETTINGS есть после выдачи. */
    suspend fun grantSecureSettings(): Boolean {
        if (hasSecureSettings()) return true
        shell.run(ShellCommand.change("pm grant --user $userId $app $WRITE_SECURE_SETTINGS"))
        return hasSecureSettings()
    }

    /** Текущий срок в миллисекундах; `null`: не задан, действует срок Android (7 дней). */
    suspend fun readKeyExpiry(): Long? =
        parseSetting(shell.run(ShellCommand.read("settings get global $KEY_EXPIRY")).stdout)

    suspend fun disableKeyExpiry(): Boolean {
        val before = readKeyExpiry()
        if (before == NEVER) return true
        if (!backup.isSaved) backup.save(before)
        shell.run(ShellCommand.change("settings put global $KEY_EXPIRY $NEVER"))
        return readKeyExpiry() == NEVER
    }

    /** Возвращает значение, которое было до [disableKeyExpiry]. */
    suspend fun restoreKeyExpiry(): Boolean {
        if (!backup.isSaved) return true
        val previous = backup.previous
        val command = if (previous == null) "settings delete global $KEY_EXPIRY"
        else "settings put global $KEY_EXPIRY ${shellQuote(previous.toString())}"
        shell.run(ShellCommand.change(command))
        return (readKeyExpiry() == previous).also { if (it) backup.clear() }
    }

    companion object {
        const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"
        const val KEY_EXPIRY = "adb_allowed_connection_time"
        const val NEVER = 0L

        /** Последняя строка-число или `null`: прошивки печатают перед ответом свои предупреждения. */
        internal fun parseSetting(output: String): Long? =
            output.lineSequence().map { it.trim() }.lastOrNull { it == "null" || it.toLongOrNull() != null }?.toLongOrNull()
    }
}
