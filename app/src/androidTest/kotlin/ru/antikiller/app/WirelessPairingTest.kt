package ru.antikiller.app

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.PairingState
import ru.antikiller.adb.connect.PersistentBinding
import ru.antikiller.adb.shell.ShellCommand
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Главный сценарий целиком: код из настроек, сопряжение, постоянная привязка, выключение и
 * включение Wi-Fi, подключение без кода. Нажимает на экраны AOSP на английском, поэтому работает
 * только на эмуляторе.
 */
@RunWith(AndroidJUnit4::class)
class WirelessPairingTest {
    private val controller get() = app.graph.connection
    private val manager get() = controller.manager
    private val connected = ConnectionState.Connected(MethodKind.WIRELESS_DEBUGGING, 2000)

    @Test
    fun pairsOnceAndReconnectsWithoutCode() {
        assumeTrue("Wireless debugging needs Android 11", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        testShell("svc wifi enable")
        waitUntil("Wi-Fi", 120) { app.graph.debugging.isWifiConnected() }

        allowingDebugging {
            testShell("settings put global adb_wifi_enabled 1")
            waitUntil("wireless debugging", 60) { app.graph.debugging.isWirelessDebuggingOn == true }
        }
        app.graph.preferences.preferredMethod = null
        app.graph.preferences.autoRestore = true
        app.graph.preferences.keepKeyForever = true

        controller.pairing.start()
        val code = openPairingCodeWindow()
        awaitPairing { it is PairingState.Ready }
        controller.pairing.submit(code)
        assertEquals(PairingState.Paired(connected), awaitPairing { it is PairingState.Paired || (it as? PairingState.Ready)?.lastFailure != null })
        assertEquals("2000\n", shell("id -u"))
        assertTrue(app.graph.debugging.canWriteSecureSettings, "WRITE_SECURE_SETTINGS was not granted")
        assertEquals("0\n", shell("settings get global ${PersistentBinding.KEY_EXPIRY}"))

        // Как на телефоне: без Wi-Fi Android выключает отладку, после возвращения её включает приложение.
        testShell("svc wifi disable")
        waitUntil("debugging to turn off", 60) { app.graph.debugging.isWirelessDebuggingOn == false }
        manager.refreshState()
        testShell("svc wifi enable")
        waitUntil("Wi-Fi", 180) { app.graph.debugging.isWifiConnected() }
        assertEquals(connected, runBlocking { manager.connect(interactive = false) })
        assertEquals("2000\n", shell("id -u"))
    }

    private fun shell(command: String) = runBlocking { manager.run(ShellCommand.read(command)).stdout }

    private fun awaitPairing(condition: (PairingState) -> Boolean): PairingState = runBlocking {
        withTimeout(60.seconds) { controller.pairing.state.first(condition) }
    }

    private fun openPairingCodeWindow(): String {
        // На телефоне параметры разработчика включает владелец семью нажатиями в сведениях о телефоне.
        // Сам экран параметров становится доступен, когда после этого открыт любой другой экран настроек.
        testShell("settings put global development_settings_enabled 1")
        openSettings(Settings.ACTION_DEVICE_INFO_SETTINGS)
        openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        val list = UiScrollable(UiSelector().packageName(SETTINGS).scrollable(true)).setMaxSearchSwipes(60)
        assertTrue(list.scrollTextIntoView("Wireless debugging"), "no Wireless debugging row")
        device.findObject(By.text("Wireless debugging")).click()
        val pair = device.wait(Until.findObject(By.text("Pair device with pairing code")), 20_000)
        assertNotNull(pair, "no pairing row").click()
        val code = device.wait(Until.findObject(By.text(Pattern.compile("\\d{6}"))), 20_000)
        return assertNotNull(code, "no code on the screen").text.also { Log.i("AntiKillerTest", "pairing window opened") }
    }

    private fun openSettings(action: String) {
        device.pressHome()
        device.wait(Until.gone(By.pkg(SETTINGS)), 20_000)
        app.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        // На экране ещё может быть прокручиваемый список самого AntiKiller.
        assertTrue(device.wait(Until.hasObject(By.pkg(SETTINGS).scrollable(true)), 60_000), "$action did not open")
        device.waitForIdle()
    }

    private fun waitUntil(what: String, seconds: Int, condition: () -> Boolean) {
        repeat(seconds * 2) { if (condition()) return else Thread.sleep(500) }
        throw AssertionError("Timed out waiting for $what")
    }

    private companion object {
        const val SETTINGS = "com.android.settings"
    }
}
