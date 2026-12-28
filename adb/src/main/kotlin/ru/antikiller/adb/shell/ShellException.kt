package ru.antikiller.adb.shell

import java.io.IOException
import kotlin.time.Duration

/** Почему не удалось подключиться. Слова для владельца подбирает интерфейс (strings.xml). */
enum class ConnectFailure {
    /** Владелец не нажимал «Подключиться» или сам отключился. */
    NOT_CONNECTED,
    UNSUPPORTED_ANDROID,
    /** Сопряжения ещё не было. */
    NOT_PAIRED,
    /** Телефон больше не признаёт ключ: нажали «Отозвать доступ» или истёк срок. */
    PAIRING_REVOKED,
    /** Файл ключа пропал или повреждён. Новый молча не создаётся. */
    KEY_DAMAGED,
    NO_WIFI,
    WIRELESS_DEBUGGING_OFF,
    /** Переключатель сразу вернулся в 0: сеть (точка доступа) ещё не разрешена. */
    NETWORK_NOT_TRUSTED,
    PORT_NOT_FOUND,
    PORT_CLOSED,
    /** Запрос ключа на экране не подтвердили. */
    AUTH_NOT_CONFIRMED,
    SHIZUKU_NOT_INSTALLED,
    SHIZUKU_NOT_RUNNING,
    SHIZUKU_NO_PERMISSION,
    ROOT_NOT_FOUND,
    ROOT_DENIED,
    /** Подключились, но `id -u` вернул не 2000 и не 0. */
    WRONG_UID,
    OTHER,
}

sealed class ShellException(message: String, cause: Throwable? = null) : IOException(message, cause) {

    /** Команда могла выполниться, но ответа нет. Прежде чем повторять, прочитай состояние. */
    abstract val outcomeUnknown: Boolean

    /** До выполнения команды дело не дошло. */
    class ConnectFailed(
        val failure: ConnectFailure,
        cause: Throwable? = null,
        val detail: String? = cause?.toString(),
    ) : ShellException("connect failed: $failure" + (detail?.let { " ($it)" } ?: ""), cause) {
        override val outcomeUnknown get() = false
    }

    /** Связь оборвалась после отправки команды. */
    class ConnectionLost(cause: Throwable?, override val outcomeUnknown: Boolean = false) :
        ShellException("connection lost" + (cause?.let { ": $it" } ?: ""), cause)

    class TimedOut(val timeout: Duration, override val outcomeUnknown: Boolean) :
        ShellException("timed out after $timeout")
}
