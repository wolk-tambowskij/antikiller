package ru.antikiller.app.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.app.graph

/**
 * С чего открывается приложение: с кодов, если подключение есть, иначе с самого подключения. Пока
 * связь восстанавливается, показываются коды: обычно она восстанавливается, и экран не прыгает.
 */
class StartViewModel(app: Application) : AndroidViewModel(app) {
    private val connection = app.graph.connection
    private val state = connection.manager.state
    private val isConnected get() = state.value is ConnectionState.Connected

    var opensCodes by mutableStateOf(isConnected || isPending(state.value, connection.isRestoring.value))
        private set

    private val decision: Job? = if (isConnected || !opensCodes) null else viewModelScope.launch {
        combine(state, connection.isRestoring, ::isPending).first { !it }
        opensCodes = isConnected
    }

    /** Вкладка, которую просит открыть уведомление. */
    internal var requested by mutableStateOf<Tab?>(null)
        private set

    internal fun request(tab: Tab?) {
        requested = tab
    }

    /** Связь может восстанавливаться и в фоне, если приложение открыли сразу после загрузки телефона. */
    private fun isPending(state: ConnectionState, isRestoring: Boolean) = isRestoring || state is ConnectionState.Connecting

    /** Владелец уже что-то делает на открытом экране: уводить его оттуда нельзя. */
    fun keep() {
        decision?.cancel()
    }
}
