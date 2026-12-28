package ru.antikiller.adb.connect

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.adb.kadb.AdbPairing
import ru.antikiller.adb.kadb.PairingFailure
import ru.antikiller.adb.kadb.PairingResult

sealed interface MdnsEvent {
    data class Found(val name: String, val port: Int) : MdnsEvent
    data class Lost(val name: String) : MdnsEvent
}

sealed interface PairingState {
    data object Idle : PairingState

    /** Окно с кодом ещё не открыто или уже закрыто. */
    data class Searching(val lastFailure: PairingFailure? = null) : PairingState

    /** Окно с кодом открыто, можно вводить код. */
    data class Ready(val port: Int, val lastFailure: PairingFailure? = null) : PairingState
    data object Working : PairingState

    /** Телефон принял ключ; [connection]: чем закончилось подключение сразу после этого. */
    data class Paired(val connection: ConnectionState) : PairingState
}

/**
 * Сопряжение от поиска порта до первого подключения. Общее для ответа в уведомлении и для поля
 * ввода в приложении.
 */
class PairingCoordinator(
    private val scope: CoroutineScope,
    private val search: () -> Flow<MdnsEvent>,
    private val pairing: AdbPairing,
    private val journal: CommandJournal,
    private val onPaired: suspend () -> ConnectionState,
) {
    private val mutableState = MutableStateFlow<PairingState>(PairingState.Idle)
    val state: StateFlow<PairingState> = mutableState

    private val ports = LinkedHashMap<String, Int>()
    private var lastFailure: PairingFailure? = null
    private var searchJob: Job? = null
    private var pairJob: Job? = null

    @Synchronized
    fun start() {
        if (searchJob?.isActive == true) return
        ports.clear()
        lastFailure = null
        mutableState.value = PairingState.Searching()
        searchJob = scope.launch { search().collect(::onEvent) }
    }

    @Synchronized
    fun stop() {
        searchJob?.cancel()
        searchJob = null
        pairJob?.cancel()
        pairJob = null
        mutableState.value = PairingState.Idle
    }

    @Synchronized
    fun submit(code: String) {
        val ready = state.value as? PairingState.Ready ?: return
        mutableState.value = PairingState.Working
        pairJob = scope.launch {
            when (val result = pairing.pair(ready.port, code)) {
                is PairingResult.Failed -> onFailed(result.failure)
                PairingResult.Paired -> {
                    stopSearch()
                    mutableState.value = PairingState.Paired(onPaired())
                }
            }
        }
    }

    @Synchronized
    private fun stopSearch() {
        searchJob?.cancel()
        searchJob = null
    }

    @Synchronized
    private fun onEvent(event: MdnsEvent) {
        when (event) {
            is MdnsEvent.Found -> {
                ports.remove(event.name)
                ports[event.name] = event.port
                journal.event(JournalEvent.PAIRING_PORT_FOUND, event.port.toString())
            }
            is MdnsEvent.Lost -> ports.remove(event.name)
        }
        if (state.value != PairingState.Working) publish()
    }

    @Synchronized
    private fun onFailed(failure: PairingFailure) {
        lastFailure = failure
        publish()
    }

    private fun publish() {
        val port = ports.values.lastOrNull()
        mutableState.value = if (port == null) PairingState.Searching(lastFailure) else PairingState.Ready(port, lastFailure)
    }
}
