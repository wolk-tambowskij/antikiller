package ru.antikiller.app

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ru.antikiller.app.ui.AntiKillerScreen
import ru.antikiller.app.ui.AntiKillerTheme

class MainActivity : ComponentActivity() {

    /** Android выключает отладку вместе с Wi-Fi, поэтому при его возвращении подключаемся снова. */
    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = graph.connection.restoreInForeground()
        override fun onLost(network: Network) = graph.connection.manager.refreshState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AntiKillerTheme { AntiKillerScreen() } }
    }

    override fun onStart() {
        super.onStart()
        graph.connection.manager.refreshState()
        graph.connection.restoreInForeground()
        val wifi = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(wifi, wifiCallback)
    }

    override fun onStop() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifiCallback)
        super.onStop()
    }
}
