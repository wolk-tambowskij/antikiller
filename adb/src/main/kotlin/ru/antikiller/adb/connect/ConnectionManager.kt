package ru.antikiller.adb.connect

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.adb.shell.CappedBuffer
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.OutputSink
import ru.antikiller.adb.shell.QueuedShellExecutor
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult
import ru.antikiller.adb.shell.ShellTransport
import kotlin.time.Duration.Companion.seconds

sealed interface ConnectionState {
    data object Idle : ConnectionState
    data class Connecting(val kind: MethodKind) : ConnectionState
    data class Connected(val kind: MethodKind, val uid: Int) : ConnectionState {
        val isRoot: Boolean get() = uid == 0
    }
    data class Failed(val kind: MethodKind?, val failure: ConnectFailure, val detail: String?) : ConnectionState
}

/**
 * Выбирает способ, держит подключение и восстанавливает его. Для остального приложения это просто
 * [ShellExecutor].
 */
class ConnectionManager(
    val methods: List<ConnectionMethod>,
    private val journal: CommandJournal,
    /** Способ, выбранный владельцем вручную; `null`: первый доступный. */
    private val preferred: () -> MethodKind?,
) : ShellExecutor {

    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = mutableState

    /** Подключаться по ходу дела можно только после явного согласия, см. [connect]. */
    @Volatile
    private var allowed = false

    @Volatile
    private var interactive = false

    private val queue = QueuedShellExecutor(journal) { establish() }

    /** Подключается, если связи ещё нет. Итог смотри в [state]. */
    suspend fun connect(interactive: Boolean): ConnectionState {
        allowed = true
        this.interactive = interactive
        try {
            queue.connect()
        } catch (_: ShellException) {
            // Причина уже в state и в журнале.
        } finally {
            this.interactive = false
        }
        return state.value
    }

    /** Отключается по нажатию владельца: сама по себе связь после этого не восстанавливается. */
    fun disconnect() {
        allowed = false
        queue.disconnect()
        if (state.value is ConnectionState.Connected) journal.event(JournalEvent.DISCONNECTED_BY_OWNER)
        mutableState.value = ConnectionState.Idle
    }

    /** Связь пропала без нашего участия, например выключили Wi-Fi. */
    fun refreshState() {
        val current = state.value
        if (current is ConnectionState.Connected && !queue.isConnected) mutableState.value = ConnectionState.Idle
    }

    override suspend fun run(command: ShellCommand): ShellResult = refreshing { queue.run(command) }

    override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit): ShellResult =
        refreshing { queue.stream(command, onLine) }

    private suspend fun <T> refreshing(block: suspend () -> T): T =
        try {
            block()
        } finally {
            refreshState()
        }

    /** Выбранный вручную способ или первый готовый; `null`, если готовых нет. */
    suspend fun choose(): ConnectionMethod? {
        preferred()?.let { kind -> methods.firstOrNull { it.kind == kind }?.let { return it } }
        return methods.firstOrNull { it.availability() == Availability.Ready }
    }

    private suspend fun establish(): ShellTransport {
        if (!allowed) throw ShellException.ConnectFailed(ConnectFailure.NOT_CONNECTED)
        val method = choose()
        if (method == null) {
            val reason = methods.firstNotNullOfOrNull { (it.availability() as? Availability.NeedsAction)?.reason }
                ?: ConnectFailure.UNSUPPORTED_ANDROID
            throw fail(null, ShellException.ConnectFailed(reason))
        }
        mutableState.value = ConnectionState.Connecting(method.kind)
        journal.event(JournalEvent.CONNECT_STARTED, method.kind.name)
        try {
            val transport = method.connect(interactive)
            val uid = try {
                readUid(transport)
            } catch (e: Throwable) {
                transport.close()
                throw e
            }
            if (!allowed) {
                transport.close()
                throw ShellException.ConnectFailed(ConnectFailure.NOT_CONNECTED)
            }
            mutableState.value = ConnectionState.Connected(method.kind, uid)
            journal.event(JournalEvent.CONNECTED, "${method.kind}: id -u = $uid")
            return transport
        } catch (e: CancellationException) {
            mutableState.value = ConnectionState.Idle
            throw e
        } catch (e: Exception) {
            val known = e as? ShellException.ConnectFailed
            throw fail(
                method.kind,
                when {
                    // `su` нашёлся, но не дал uid 0: отказал владелец или менеджер root.
                    method.kind == MethodKind.ROOT && known?.failure != ConnectFailure.ROOT_NOT_FOUND && allowed ->
                        ShellException.ConnectFailed(ConnectFailure.ROOT_DENIED, e, known?.detail ?: e.toString())
                    known != null -> known
                    else -> ShellException.ConnectFailed(ConnectFailure.OTHER, e)
                },
            )
        }
    }

    private fun fail(kind: MethodKind?, error: ShellException.ConnectFailed): ShellException.ConnectFailed {
        journal.event(JournalEvent.CONNECT_FAILED, listOfNotNull(kind, error.failure, error.detail).joinToString(": "))
        mutableState.value =
            if (allowed) ConnectionState.Failed(kind, error.failure, error.detail) else ConnectionState.Idle
        return error
    }

    /** Подключением считается только ответ `id -u`, а не открытый порт. */
    private suspend fun readUid(transport: ShellTransport): Int {
        val out = CappedBuffer(limit = 4096)
        val err = CappedBuffer(limit = 4096)
        val sink = object : OutputSink {
            override fun stdout(bytes: ByteArray, offset: Int, length: Int) = out.append(bytes, offset, length)
            override fun stderr(bytes: ByteArray, offset: Int, length: Int) = err.append(bytes, offset, length)
        }
        withTimeoutOrNull(UID_TIMEOUT) { transport.exec("id -u", sink) }
            ?: throw ShellException.ConnectFailed(ConnectFailure.OTHER, detail = "id -u: no answer in $UID_TIMEOUT")
        val uid = out.text().trim().toIntOrNull()
        if (uid != SHELL_UID && uid != ROOT_UID) {
            throw ShellException.ConnectFailed(ConnectFailure.WRONG_UID, detail = (out.text() + err.text()).trim().take(200))
        }
        return uid
    }

    companion object {
        const val SHELL_UID = 2000
        const val ROOT_UID = 0

        /** Запас на окно Magisk или KernelSU: первый `su` ждёт ответа владельца. */
        private val UID_TIMEOUT = 45.seconds
    }
}
