/*
 * Порядок поиска службы ADB через NsdManager и проверка «служба этого же телефона» взяты из
 * Shizuku (RikkaApps/Shizuku, AdbMdns.kt), Apache License 2.0. Переписано на Flow, добавлены
 * очередь разрешения имён и повтор. Текст лицензии: licenses/Apache-2.0.txt.
 */
package ru.antikiller.adb.platform

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.connect.MdnsEvent
import ru.antikiller.adb.connect.isListening
import ru.antikiller.adb.connect.isOwnService
import ru.antikiller.adb.connect.ownAddresses
import java.net.InetAddress
import kotlin.coroutines.resume

/** Порты отладки по Wi-Fi этого телефона. Поиск идёт, пока кто-то собирает поток. */
class MdnsPorts(private val context: Context) {

    fun pairing(): Flow<MdnsEvent> = discover("_adb-tls-pairing._tcp")

    fun connect(): Flow<Int> = discover("_adb-tls-connect._tcp").mapNotNull { (it as? MdnsEvent.Found)?.port }

    private fun discover(type: String): Flow<MdnsEvent> = callbackFlow {
        val nsd = context.getSystemService(NsdManager::class.java)
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                found.trySend(info)
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                trySend(MdnsEvent.Lost(info.serviceName))
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "discovery of $serviceType failed: $errorCode")
                close()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        // До Android 14 система разрешает только одно имя за раз.
        launch {
            for (info in found) {
                val resolved = nsd.resolve(info) ?: continue
                if (isOwnService(resolved.addresses(), ownAddresses()) && isListening(resolved.port)) {
                    trySend(MdnsEvent.Found(resolved.serviceName, resolved.port))
                }
            }
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    private suspend fun NsdManager.resolve(info: NsdServiceInfo): NsdServiceInfo? {
        repeat(RESOLVE_ATTEMPTS) {
            withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolveOnce(info) }?.let { return it }
            delay(RESOLVE_PAUSE_MS)
        }
        return null
    }

    @Suppress("DEPRECATION") // Замена есть только с API 34, а старый вызов работает везде.
    private suspend fun NsdManager.resolveOnce(info: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { continuation ->
            resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (continuation.isActive) continuation.resume(info)
                }
            })
        }

    private fun NsdServiceInfo.addresses(): List<InetAddress> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) hostAddresses
        else @Suppress("DEPRECATION") listOfNotNull(host)

    private companion object {
        const val TAG = "AntiKiller/mdns"
        const val RESOLVE_ATTEMPTS = 5
        const val RESOLVE_TIMEOUT_MS = 5_000L
        const val RESOLVE_PAUSE_MS = 300L
    }
}
