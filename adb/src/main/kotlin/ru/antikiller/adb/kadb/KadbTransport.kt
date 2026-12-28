package ru.antikiller.adb.kadb

import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCertException
import com.flyfishxu.kadb.exception.AdbAuthException
import com.flyfishxu.kadb.exception.AdbPairAuthException
import com.flyfishxu.kadb.shell.AdbShellPacket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.key.KeyDamagedException
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.OutputSink
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellTransport
import ru.antikiller.adb.shell.cancellableBlocking
import java.io.IOException
import java.net.ConnectException
import kotlin.time.Duration

/** Shell через adbd этого же телефона (отладка по Wi-Fi и ADB по TCP). */
class KadbTransport private constructor(
    private val kadb: Kadb,
    private val dispatcher: CoroutineDispatcher,
) : ShellTransport {

    override val isOpen: Boolean get() = kadb.connectionCheck()

    override suspend fun exec(command: String, sink: OutputSink): Int =
        cancellableBlocking(dispatcher, onCancel = ::close) {
            // Kadb подключается сам и заново. Здесь это запрещено: если связь уже пропала,
            // об этом должен узнать исполнитель, он и решает, можно ли повторять команду.
            if (!kadb.connectionCheck()) throw ShellException.ConnectionLost(null)
            try {
                // Пакеты читаются байтами: Kadb.shell() декодирует каждый пакет отдельно и
                // портит буквы, разрезанные границей пакета.
                kadb.openShell(command).use { stream ->
                    var exitCode: Int? = null
                    while (exitCode == null) {
                        when (val packet = stream.read()) {
                            is AdbShellPacket.StdOut -> sink.stdout(packet.payload, 0, packet.payload.size)
                            is AdbShellPacket.StdError -> sink.stderr(packet.payload, 0, packet.payload.size)
                            is AdbShellPacket.Exit -> exitCode = packet.payload[0].toUByte().toInt()
                        }
                    }
                    exitCode
                }
            } catch (e: IOException) {
                throw ShellException.ConnectionLost(e)
            } catch (e: IllegalStateException) {
                throw ShellException.ConnectionLost(e)
            }
        }

    override fun close() = kadb.close()

    companion object {
        const val LOCALHOST = "127.0.0.1"
        private const val SHELL_V2 = "shell_v2"

        /**
         * Подключается к adbd на этом телефоне.
         *
         * [timeout] включает ожидание, пока владелец подтвердит ключ на экране (ADB по TCP).
         * [authFailure]: чем считать истёкшее ожидание ответа от adbd.
         */
        suspend fun connect(
            port: Int,
            timeout: Duration,
            authFailure: ConnectFailure,
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): KadbTransport {
            val kadb = Kadb.create(LOCALHOST, port, connectTimeout = CONNECT_TIMEOUT_MS)
            try {
                val hasShellV2 = withTimeoutOrNull(timeout) {
                    cancellableBlocking(dispatcher, onCancel = kadb::close) { kadb.supportsFeature(SHELL_V2) }
                } ?: throw ShellException.ConnectFailed(authFailure, detail = "no answer from adbd in $timeout")
                // shell_v2 есть с Android 7. Без него нет ни кода возврата, ни отдельного stderr.
                if (!hasShellV2) throw ShellException.ConnectFailed(ConnectFailure.OTHER, detail = "adbd without $SHELL_V2")
                return KadbTransport(kadb, dispatcher)
            } catch (e: Exception) {
                kadb.close()
                throw if (e is ShellException || e is CancellationException) e else ShellException.ConnectFailed(classify(e), e)
            }
        }

        internal fun classify(error: Throwable): ConnectFailure {
            val chain = generateSequence(error) { it.cause }.take(10).toList()
            return when {
                chain.any { it is KeyDamagedException || it is KadbCertException } -> ConnectFailure.KEY_DAMAGED
                chain.any { it is AdbPairAuthException } -> ConnectFailure.PAIRING_REVOKED
                chain.any { it is AdbAuthException } -> ConnectFailure.AUTH_NOT_CONFIRMED
                chain.any { it is ConnectException } -> ConnectFailure.PORT_CLOSED
                else -> ConnectFailure.OTHER
            }
        }

        private const val CONNECT_TIMEOUT_MS = 5_000
    }
}
