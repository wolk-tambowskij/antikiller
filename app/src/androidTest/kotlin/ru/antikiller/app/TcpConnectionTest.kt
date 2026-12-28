package ru.antikiller.app

import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.currentUser
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.app.connection.ShellRights
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Настоящий adbd эмулятора на 127.0.0.1:5555, порт открывает ci/emulator-tests.sh. */
@RunWith(AndroidJUnit4::class)
class TcpConnectionTest {
    @get:Rule
    val screen = createEmptyComposeRule()

    private val manager get() = app.graph.connection.manager

    @Before
    fun connect() {
        app.graph.preferences.preferredMethod = MethodKind.ADB_TCP
        val state = allowingDebugging { runBlocking { manager.connect(interactive = true) } }
        assertEquals(ConnectionState.Connected(MethodKind.ADB_TCP, 2000), state)
    }

    @After
    fun disconnect() {
        manager.disconnect()
        app.graph.preferences.preferredMethod = null
    }

    @Test
    fun commandsReturnCodeOutputAndErrors() = runBlocking {
        val result = manager.run(ShellCommand.read("echo 'Привет, мир'; echo oops >&2; exit 5"))
        assertEquals(5, result.exitCode)
        assertEquals("Привет, мир\n", result.stdout)
        assertEquals("oops\n", result.stderr)
    }

    @Test
    fun largeOutputIsStreamed() = runBlocking {
        var lines = 0
        val result = manager.stream(ShellCommand.read("dumpsys package", timeout = 120.seconds)) { lines++ }
        assertEquals(0, result.exitCode)
        assertTrue(lines > 1_000, "only $lines lines")
    }

    @Test
    fun hangingCommandIsStoppedAndConnectionRecovers() = runBlocking {
        assertFailsWith<ShellException.TimedOut> { manager.run(ShellCommand.read("sleep 60", timeout = 2.seconds)) }
        assertEquals("ok\n", manager.run(ShellCommand.read("echo ok")).stdout)
    }

    @Test
    fun secondConnectionNeedsNoConfirmation() = runBlocking {
        manager.disconnect()
        assertEquals(ConnectionState.Connected(MethodKind.ADB_TCP, 2000), manager.connect(interactive = false))
    }

    @Test
    fun appOpensOnCodesOnlyWhenConnected() {
        ActivityScenario.launch(MainActivity::class.java).use { assertOpens("codes") }
        manager.disconnect()
        ActivityScenario.launch(MainActivity::class.java).use { assertOpens("status") }
    }

    private fun assertOpens(tag: String) =
        screen.waitUntil(30_000) { screen.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun shellHasItsUsualRights() = runBlocking {
        assertEquals(emptyList(), ShellRights.missing(app))
        assertEquals(0, manager.currentUser())
        val permission = "android.permission.WRITE_SECURE_SETTINGS"
        assertEquals(0, manager.run(ShellCommand.change("pm grant --user 0 ${app.packageName} $permission")).exitCode)
        assertTrue(app.graph.debugging.canWriteSecureSettings)
    }
}
