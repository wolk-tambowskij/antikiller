package ru.antikiller.adb.connect

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellTransport
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** То, что алгоритму подключения нужно от телефона. Отделено, чтобы проверять его без Android. */
interface WirelessEnvironment {
    val isPaired: Boolean
    fun isWifiConnected(): Boolean

    /** Положение переключателя «Отладка по Wi-Fi»; `null`, если прочитать нельзя. */
    fun isWirelessDebuggingOn(): Boolean?

    /** Включает переключатель. `false`: нет права WRITE_SECURE_SETTINGS или прошивка не дала. */
    fun enableWirelessDebugging(): Boolean

    /** Порты `_adb-tls-connect._tcp` этого телефона, по мере обнаружения. */
    fun connectPorts(): Flow<Int>

    suspend fun open(port: Int): ShellTransport
}

/**
 * Подключение к отладке по Wi-Fi без ввода кода: включить переключатель, дождаться порта,
 * подключиться сохранённым ключом.
 */
class WirelessConnector(
    private val environment: WirelessEnvironment,
    private val journal: CommandJournal,
) {
    suspend fun connect(interactive: Boolean): ShellTransport {
        if (!environment.isPaired) fail(ConnectFailure.NOT_PAIRED)
        if (!environment.isWifiConnected()) fail(ConnectFailure.NO_WIFI)
        if (environment.isWirelessDebuggingOn() == false) turnOn(interactive)
        return awaitPort()
    }

    private suspend fun turnOn(interactive: Boolean) {
        if (!environment.enableWirelessDebugging()) fail(ConnectFailure.WIRELESS_DEBUGGING_OFF)
        // Android возвращает 0, если сеть не разрешена, и показывает свой запрос. После
        // «Разрешить» он сам ставит 1.
        delay(SETTLE)
        if (environment.isWirelessDebuggingOn() != false) {
            journal.event(JournalEvent.WIRELESS_DEBUGGING_ENABLED)
            return
        }
        val trusted = interactive && withTimeoutOrNull(TRUST_DIALOG) {
            while (environment.isWirelessDebuggingOn() == false) delay(POLL)
            true
        } == true
        if (!trusted) {
            fail(if (environment.isWifiConnected()) ConnectFailure.NETWORK_NOT_TRUSTED else ConnectFailure.NO_WIFI)
        }
        journal.event(JournalEvent.WIRELESS_DEBUGGING_ENABLED)
    }

    private suspend fun awaitPort(): ShellTransport {
        var last: ShellException.ConnectFailed? = null
        val transport = withTimeoutOrNull(PORT_TIMEOUT) {
            environment.connectPorts().distinctUntilChanged().mapNotNull { port ->
                journal.event(JournalEvent.CONNECT_PORT_FOUND, port.toString())
                try {
                    environment.open(port)
                } catch (e: ShellException.ConnectFailed) {
                    // Порт мог остаться в mDNS от прошлого включения: ждём следующий.
                    if (e.failure != ConnectFailure.PORT_CLOSED && e.failure != ConnectFailure.OTHER) throw e
                    last = e
                    null
                }
            }.first()
        }
        return transport ?: throw last ?: ShellException.ConnectFailed(
            if (environment.isWirelessDebuggingOn() == false) ConnectFailure.WIRELESS_DEBUGGING_OFF
            else ConnectFailure.PORT_NOT_FOUND,
        )
    }

    private fun fail(failure: ConnectFailure): Nothing = throw ShellException.ConnectFailed(failure)

    private companion object {
        val SETTLE: Duration = 700.milliseconds
        val POLL: Duration = 300.milliseconds
        val TRUST_DIALOG: Duration = 60.seconds
        val PORT_TIMEOUT: Duration = 20.seconds
    }
}
