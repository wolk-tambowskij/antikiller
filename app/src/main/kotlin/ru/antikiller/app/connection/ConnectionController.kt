package ru.antikiller.app.connection

import android.app.Application
import android.os.Build
import android.os.Process
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.antikiller.adb.connect.ConnectionManager
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.PairingCoordinator
import ru.antikiller.adb.connect.PersistentBinding
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.adb.kadb.AdbPairing
import ru.antikiller.adb.platform.MdnsPorts
import ru.antikiller.adb.platform.RootMethod
import ru.antikiller.adb.platform.ShizukuMethod
import ru.antikiller.adb.platform.TcpMethod
import ru.antikiller.adb.platform.WirelessMethod
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.app.AppGraph
import kotlin.time.Duration.Companion.seconds

/** Что получилось с постоянной привязкой. `null`: ещё не проверялось. */
data class BindingStatus(
    val canEnableDebugging: Boolean? = null,
    val keyKeptForever: Boolean? = null,
)

class ConnectionController(private val app: Application, private val graph: AppGraph) {

    private val mdns = MdnsPorts(app)

    val manager = ConnectionManager(
        methods = listOf(
            WirelessMethod(graph.debugging, graph.keyStore, mdns, graph.journal),
            TcpMethod(),
            ShizukuMethod(app),
            RootMethod(),
        ),
        journal = graph.journal,
        preferred = { graph.preferences.preferredMethod },
    )

    val pairing = PairingCoordinator(
        scope = graph.scope,
        search = mdns::pairing,
        pairing = AdbPairing(graph.keyStore, graph.journal, deviceName = "AntiKiller"),
        journal = graph.journal,
        onPaired = ::afterPairing,
    )

    private val binding = PersistentBinding(
        shell = manager,
        app = PackageName.of(app.packageName),
        userId = Process.myUid() / UIDS_PER_USER,
        backup = graph.preferences,
        hasSecureSettings = { graph.debugging.canWriteSecureSettings },
    )

    private val mutableBindingStatus = MutableStateFlow(BindingStatus())
    val bindingStatus: StateFlow<BindingStatus> = mutableBindingStatus

    private val restoring = Mutex()

    private val mutableRestoring = MutableStateFlow(false)

    /** Идёт восстановление при открытом приложении: есть связь или нет, станет ясно, когда оно закончится. */
    val isRestoring: StateFlow<Boolean> = mutableRestoring

    /** Владелец сам отключился: до следующего запуска приложения связь не навязываем. */
    @Volatile
    private var stayDisconnected = false

    fun connect() {
        stayDisconnected = false
        graph.scope.launch {
            if (manager.connect(interactive = true) is ConnectionState.Connected) applyBinding()
        }
    }

    fun disconnect() {
        stayDisconnected = true
        manager.disconnect()
    }

    /** Сменить способ: текущая связь закрывается, новая открывается по кнопке. */
    fun choose(kind: MethodKind?) {
        if (graph.preferences.preferredMethod == kind) return
        graph.preferences.preferredMethod = kind
        manager.disconnect()
    }

    /** Восстановление при открытом приложении и при появлении Wi-Fi. Без согласия ничего не делает. */
    fun restoreInForeground() {
        if (stayDisconnected || !mayRestore()) return
        val state = manager.state.value
        if (state is ConnectionState.Connected || state is ConnectionState.Connecting) return
        if (!mutableRestoring.compareAndSet(expect = false, update = true)) return
        graph.scope.launch {
            try {
                if (canRestoreSilently()) manager.connect(interactive = true)
            } finally {
                mutableRestoring.value = false
            }
        }
    }

    /** Восстановление после загрузки телефона, когда приложение закрыто. */
    suspend fun restoreInBackground() = restoring.withLock {
        if (!mayRestore() || !canRestoreSilently()) return@withLock
        graph.journal.event(JournalEvent.RESTORE_STARTED)
        repeat(RESTORE_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RESTORE_PAUSE)
            val state = manager.connect(interactive = false)
            // Сразу после загрузки mDNS и adbd поднимаются не мгновенно. Остальное повтор не исправит.
            val temporary = state is ConnectionState.Failed &&
                (state.failure == ConnectFailure.PORT_NOT_FOUND || state.failure == ConnectFailure.PORT_CLOSED || state.failure == ConnectFailure.OTHER)
            if (!temporary) return@withLock
        }
    }

    fun mayRestore(): Boolean = graph.preferences.autoRestore && graph.keyStore.isPaired

    /** Shizuku и root сами по себе в фоне не нужны, а `su` ещё и показал бы свой запрос. */
    private suspend fun canRestoreSilently(): Boolean = manager.choose()?.kind == MethodKind.WIRELESS_DEBUGGING

    /** Забыть ключ этого приложения. На телефоне запись в списке сопряжённых остаётся. */
    fun forgetPairing() {
        manager.disconnect()
        graph.keyStore.forgetPairing()
        mutableBindingStatus.value = BindingStatus()
    }

    fun setAutoRestore(allowed: Boolean) {
        graph.preferences.autoRestore = allowed
        if (allowed) applyBindingLater()
    }

    fun setKeepKeyForever(keep: Boolean) {
        graph.preferences.keepKeyForever = keep
        graph.scope.launch {
            if (keep) applyBinding() else shellOrNull { binding.restoreKeyExpiry() }?.let { publishExpiry() }
        }
    }

    private fun applyBindingLater() {
        graph.scope.launch { applyBinding() }
    }

    private suspend fun afterPairing(): ConnectionState {
        stayDisconnected = false
        // Ручной выбор другого способа не должен мешать только что сделанному сопряжению.
        graph.preferences.preferredMethod = null
        val state = manager.connect(interactive = true)
        if (state is ConnectionState.Connected) applyBinding()
        return state
    }

    /** Делает только то, на что владелец согласился в мастере, и показывает прочитанный результат. */
    private suspend fun applyBinding() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !graph.keyStore.isPaired) return
        if (manager.state.value !is ConnectionState.Connected) return
        if (graph.preferences.autoRestore) {
            val granted = shellOrNull { binding.grantSecureSettings() }
            mutableBindingStatus.value = mutableBindingStatus.value.copy(canEnableDebugging = granted)
        }
        when {
            graph.preferences.keepKeyForever -> shellOrNull { binding.disableKeyExpiry() }
            // Владелец снял галочку, когда связи не было: возвращаем прежний срок сейчас.
            graph.preferences.isSaved -> shellOrNull { binding.restoreKeyExpiry() }
        }
        publishExpiry()
    }

    private suspend fun publishExpiry() {
        val kept = shellOrNull { binding.readKeyExpiry() == PersistentBinding.NEVER }
        mutableBindingStatus.value = mutableBindingStatus.value.copy(keyKeptForever = kept)
    }

    /** Подробности ошибки уже в журнале. */
    private suspend fun <T> shellOrNull(block: suspend () -> T): T? =
        try {
            block()
        } catch (_: ShellException) {
            null
        }

    private companion object {
        const val UIDS_PER_USER = 100_000
        const val RESTORE_ATTEMPTS = 3
        val RESTORE_PAUSE = 5.seconds
    }
}
