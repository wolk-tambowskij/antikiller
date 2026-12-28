package ru.antikiller.adb.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.flow.Flow
import ru.antikiller.adb.connect.Availability
import ru.antikiller.adb.connect.ConnectionMethod
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.WirelessConnector
import ru.antikiller.adb.connect.WirelessEnvironment
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.kadb.KadbTransport
import ru.antikiller.adb.key.StrictKeyStore
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellTransport
import kotlin.time.Duration.Companion.seconds

/** Что видно приложению о настройках отладки. */
class DebuggingSettings(private val context: Context) {
    private val resolver = context.contentResolver

    val isDeveloperModeOn: Boolean
        get() = Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** `null`: прошивка не даёт прочитать настройку. */
    val isWirelessDebuggingOn: Boolean?
        get() = runCatching { Settings.Global.getInt(resolver, ADB_WIFI_ENABLED, 0) == 1 }.getOrNull()

    val canWriteSecureSettings: Boolean
        get() = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun enableWirelessDebugging(): Boolean =
        canWriteSecureSettings && runCatching { Settings.Global.putInt(resolver, ADB_WIFI_ENABLED, 1) }.getOrDefault(false)

    @SuppressLint("MissingPermission") // ACCESS_NETWORK_STATE объявлено в манифесте модуля.
    fun isWifiConnected(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION") // Активной может быть и мобильная сеть, а нужна любая Wi-Fi.
        return manager.allNetworks.any {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    private companion object {
        /** `Settings.Global.ADB_WIFI_ENABLED` скрыта из SDK. */
        const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    }
}

/** Отладка по Wi-Fi, Android 11 и новее. */
class WirelessMethod(
    private val settings: DebuggingSettings,
    private val keyStore: StrictKeyStore,
    private val mdns: MdnsPorts,
    private val journal: CommandJournal,
) : ConnectionMethod {

    override val kind = MethodKind.WIRELESS_DEBUGGING

    override suspend fun availability(): Availability = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R -> Availability.Unsupported(ConnectFailure.UNSUPPORTED_ANDROID)
        !keyStore.isPaired -> Availability.NeedsAction(ConnectFailure.NOT_PAIRED)
        else -> Availability.Ready
    }

    override suspend fun connect(interactive: Boolean): ShellTransport {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw ShellException.ConnectFailed(ConnectFailure.UNSUPPORTED_ANDROID)
        }
        return WirelessConnector(environment, journal).connect(interactive)
    }

    private val environment = object : WirelessEnvironment {
        override val isPaired: Boolean get() = keyStore.isPaired
        override fun isWifiConnected() = settings.isWifiConnected()
        override fun isWirelessDebuggingOn() = settings.isWirelessDebuggingOn
        override fun enableWirelessDebugging() = settings.enableWirelessDebugging()
        override fun connectPorts(): Flow<Int> = mdns.connect()
        override suspend fun open(port: Int): ShellTransport =
            KadbTransport.connect(port, timeout = 10.seconds, authFailure = ConnectFailure.OTHER)
    }
}
