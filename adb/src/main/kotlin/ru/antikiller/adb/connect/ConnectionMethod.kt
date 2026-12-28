package ru.antikiller.adb.connect

import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.ShellTransport

/** Способы подключения в порядке предпочтения. */
enum class MethodKind { WIRELESS_DEBUGGING, ADB_TCP, SHIZUKU, ROOT }

sealed interface Availability {
    data object Ready : Availability

    /** Способ возможен, но от владельца что-то нужно. */
    data class NeedsAction(val reason: ConnectFailure) : Availability

    /** На этом телефоне способа нет. */
    data class Unsupported(val reason: ConnectFailure) : Availability
}

interface ConnectionMethod {
    val kind: MethodKind

    /** Проверяет на месте, без запросов к владельцу и без изменений на телефоне. */
    suspend fun availability(): Availability

    /**
     * Подключается. [interactive]: владелец смотрит на экран, можно подождать, пока он ответит на
     * системный запрос. Ошибка: [ru.antikiller.adb.shell.ShellException.ConnectFailed].
     */
    suspend fun connect(interactive: Boolean): ShellTransport
}
