package ru.antikiller.adb.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.antikiller.adb.connect.Availability
import ru.antikiller.adb.connect.ConnectionMethod
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.isListening
import ru.antikiller.adb.kadb.KadbTransport
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.ShellTransport
import kotlin.time.Duration.Companion.seconds

/** ADB по TCP после `adb tcpip 5555`. Основной способ для Android 8–10. */
class TcpMethod(private val port: Int = DEFAULT_PORT) : ConnectionMethod {

    override val kind = MethodKind.ADB_TCP

    override suspend fun availability(): Availability = withContext(Dispatchers.IO) {
        if (isListening(port)) Availability.Ready else Availability.NeedsAction(ConnectFailure.PORT_CLOSED)
    }

    override suspend fun connect(interactive: Boolean): ShellTransport = KadbTransport.connect(
        port,
        // Первый раз телефон спрашивает, разрешить ли отладку этому ключу.
        timeout = if (interactive) 60.seconds else 10.seconds,
        authFailure = ConnectFailure.AUTH_NOT_CONFIRMED,
    )

    companion object {
        const val DEFAULT_PORT = 5555
    }
}
