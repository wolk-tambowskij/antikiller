package ru.antikiller.app

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import ru.antikiller.app.ui.AntiKillerScreen
import ru.antikiller.app.ui.AntiKillerTheme
import ru.antikiller.app.ui.StartViewModel
import ru.antikiller.app.ui.Tab

class MainActivity : ComponentActivity() {

    private val start: StartViewModel by viewModels()

    /** Android выключает отладку вместе с Wi-Fi, поэтому при его возвращении подключаемся снова. */
    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = graph.connection.restoreInForeground()
        override fun onLost(network: Network) = graph.connection.manager.refreshState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) showRequested(intent)
        setContent { AntiKillerTheme { AntiKillerScreen(start) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showRequested(intent)
    }

    /** Уведомление просит открыть нужную вкладку. Больше ничего через Intent попросить нельзя. */
    private fun showRequested(intent: Intent) {
        if (intent.getBooleanExtra(SHOW_KILLERS, false)) start.request(Tab.KILLERS)
    }

    override fun onStart() {
        super.onStart()
        graph.connection.manager.refreshState()
        graph.connection.restoreInForeground()
        graph.killers.refreshIfOld()
        val wifi = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(wifi, wifiCallback)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        start.keep()
    }

    override fun onStop() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifiCallback)
        super.onStop()
    }

    companion object {
        private const val SHOW_KILLERS = "show_killers"

        fun killers(context: Context): Intent = Intent(context, MainActivity::class.java).putExtra(SHOW_KILLERS, true)
    }
}
