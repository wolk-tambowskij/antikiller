package ru.antikiller.app.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import ru.antikiller.adb.connect.Availability
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.app.connection.FirmwareHint
import ru.antikiller.app.connection.FirmwareHints
import ru.antikiller.app.connection.PairingService
import ru.antikiller.app.connection.ShellRights
import ru.antikiller.app.graph

/** Состояние телефона, которое владелец меняет в настройках, а мастер только показывает. */
data class PhoneState(
    val developerMode: Boolean = false,
    val wifi: Boolean = false,
    /** `null`: прошивка не даёт прочитать. */
    val wirelessDebugging: Boolean? = null,
    val notifications: Boolean = false,
    val paired: Boolean = false,
    val canEnableDebugging: Boolean = false,
    val autoRestore: Boolean = false,
    val keepKeyForever: Boolean = false,
    /** Срок ещё не возвращён к прежнему значению. */
    val expiryChanged: Boolean = false,
    val preferred: MethodKind? = null,
    val methods: Map<MethodKind, Availability> = emptyMap(),
)

data class RestrictedShell(val missing: List<String>, val hint: FirmwareHint?)

class ConnectionViewModel(private val app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    private val controller = graph.connection

    val supportsWireless: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val connection = controller.manager.state
    val pairing = controller.pairing.state
    val binding = controller.bindingStatus

    /** Настройки меняются в другом приложении, событий о них нет: перечитываем, пока экран виден. */
    val phone: StateFlow<PhoneState?> = flow {
        while (true) {
            emit(read())
            delay(POLL_MS)
        }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val restrictedShell: StateFlow<RestrictedShell?> = connection.map { state ->
        if (state !is ConnectionState.Connected || state.isRoot) return@map null
        ShellRights.missing(app).takeIf { it.isNotEmpty() }?.let { RestrictedShell(it, FirmwareHints.forThisPhone(app)) }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    fun connect() = controller.connect()
    fun disconnect() = controller.disconnect()
    fun choose(kind: MethodKind?) = controller.choose(kind)
    fun setAutoRestore(allowed: Boolean) = controller.setAutoRestore(allowed)
    fun setKeepKeyForever(keep: Boolean) = controller.setKeepKeyForever(keep)
    fun forgetPairing() = controller.forgetPairing()

    /** Согласия сохраняются только здесь, по нажатию «Начать сопряжение». */
    fun startPairing(autoRestore: Boolean, keepKeyForever: Boolean) {
        graph.preferences.autoRestore = autoRestore
        graph.preferences.keepKeyForever = keepKeyForever
        PairingService.start(app)
    }

    fun stopPairing() {
        controller.pairing.stop()
        PairingService.stop(app)
    }

    fun submitCode(code: String) = controller.pairing.submit(code)

    private suspend fun read() = PhoneState(
        developerMode = graph.debugging.isDeveloperModeOn,
        wifi = graph.debugging.isWifiConnected(),
        wirelessDebugging = graph.debugging.isWirelessDebuggingOn,
        notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        paired = graph.keyStore.isPaired,
        canEnableDebugging = graph.debugging.canWriteSecureSettings,
        autoRestore = graph.preferences.autoRestore,
        keepKeyForever = graph.preferences.keepKeyForever,
        expiryChanged = graph.preferences.isSaved,
        preferred = graph.preferences.preferredMethod,
        methods = controller.manager.methods.associate { it.kind to it.availability() },
    )

    private companion object {
        const val POLL_MS = 1_000L
    }
}
