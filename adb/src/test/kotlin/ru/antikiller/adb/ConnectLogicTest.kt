package ru.antikiller.adb

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import ru.antikiller.adb.connect.Availability
import ru.antikiller.adb.connect.ConnectionManager
import ru.antikiller.adb.connect.ConnectionMethod
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.KeyExpiryBackup
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.PersistentBinding
import ru.antikiller.adb.connect.WirelessConnector
import ru.antikiller.adb.connect.WirelessEnvironment
import ru.antikiller.adb.connect.parseCurrentUser
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.kadb.AdbPairing
import ru.antikiller.adb.kadb.PairingFailure
import ru.antikiller.adb.kadb.PairingResult
import ru.antikiller.adb.key.StrictKeyStore
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.OutputSink
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult
import ru.antikiller.adb.shell.ShellTransport
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeTransport(private val uid: String = "2000") : ShellTransport {
    override var isOpen = true
    val commands = mutableListOf<String>()
    override suspend fun exec(command: String, sink: OutputSink): Int {
        if (!isOpen) throw ShellException.ConnectionLost(null)
        commands += command
        val answer = (if (command == "id -u") uid else "ok").toByteArray()
        sink.stdout(answer, 0, answer.size)
        return 0
    }

    override fun close() {
        isOpen = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WirelessConnectorTest {
    private val journal = CommandJournal(file = null)

    private inner class Phone(
        override val isPaired: Boolean = true,
        var wifi: Boolean = true,
        var switch: Boolean? = true,
        val canWrite: Boolean = true,
        /** Что делает Android после записи единицы. */
        val afterEnable: (Phone) -> Unit = { it.switch = true },
        val ports: Flow<Int> = flow { emit(40001); awaitCancellation() },
        val onOpen: (Int) -> ShellTransport = { FakeTransport() },
    ) : WirelessEnvironment {
        var enableCalls = 0
        override fun isWifiConnected() = wifi
        override fun isWirelessDebuggingOn() = switch
        override fun enableWirelessDebugging(): Boolean {
            enableCalls++
            if (canWrite) afterEnable(this)
            return canWrite
        }

        override fun connectPorts() = ports
        override suspend fun open(port: Int) = onOpen(port)
    }

    private suspend fun failure(phone: Phone, interactive: Boolean = false) =
        assertFailsWith<ShellException.ConnectFailed> { WirelessConnector(phone, journal).connect(interactive) }.failure

    @Test
    fun `connects when debugging is already on`() = runTest {
        val phone = Phone()
        assertTrue(WirelessConnector(phone, journal).connect(interactive = false).isOpen)
        assertEquals(0, phone.enableCalls)
    }

    @Test
    fun `turns debugging on after a reboot`() = runTest {
        val phone = Phone(switch = false)
        assertTrue(WirelessConnector(phone, journal).connect(interactive = false).isOpen)
        assertEquals(1, phone.enableCalls)
    }

    @Test
    fun `nothing is touched without pairing or wifi`() = runTest {
        val unpaired = Phone(isPaired = false, switch = false)
        assertEquals(ConnectFailure.NOT_PAIRED, failure(unpaired))
        val offline = Phone(wifi = false, switch = false)
        assertEquals(ConnectFailure.NO_WIFI, failure(offline))
        assertEquals(0, unpaired.enableCalls + offline.enableCalls)
    }

    @Test
    fun `asks for the switch when it cannot be turned on`() = runTest {
        assertEquals(ConnectFailure.WIRELESS_DEBUGGING_OFF, failure(Phone(switch = false, canWrite = false)))
    }

    @Test
    fun `switch falling back to zero means the network is not trusted`() = runTest {
        assertEquals(ConnectFailure.NETWORK_NOT_TRUSTED, failure(Phone(switch = false, afterEnable = { it.switch = false })))
        assertEquals(ConnectFailure.NO_WIFI, failure(Phone(switch = false, afterEnable = { it.switch = false; it.wifi = false })))
    }

    @Test
    fun `waits for the owner to trust the network only when they are looking`() = runTest {
        var polls = 0
        val phone = object : WirelessEnvironment by Phone(switch = false, afterEnable = { }) {
            override fun isWirelessDebuggingOn() = ++polls > 20
        }
        assertTrue(WirelessConnector(phone, journal).connect(interactive = true).isOpen)
    }

    @Test
    fun `stale port is skipped`() = runTest {
        val phone = Phone(
            ports = flow { emit(1); delay(2_000); emit(2); awaitCancellation() },
            onOpen = { if (it == 1) throw ShellException.ConnectFailed(ConnectFailure.PORT_CLOSED) else FakeTransport() },
        )
        assertTrue(WirelessConnector(phone, journal).connect(interactive = false).isOpen)
        assertEquals(2_000, currentTime)
    }

    @Test
    fun `revoked pairing is reported at once`() = runTest {
        val phone = Phone(onOpen = { throw ShellException.ConnectFailed(ConnectFailure.PAIRING_REVOKED) })
        assertEquals(ConnectFailure.PAIRING_REVOKED, failure(phone))
        assertEquals(0, currentTime)
    }

    @Test
    fun `silence in mdns ends with a clear reason`() = runTest {
        assertEquals(ConnectFailure.PORT_NOT_FOUND, failure(Phone(ports = flow { awaitCancellation() })))
        assertEquals(
            ConnectFailure.PORT_CLOSED,
            failure(Phone(onOpen = { throw ShellException.ConnectFailed(ConnectFailure.PORT_CLOSED) })),
        )
    }
}

class ConnectionManagerTest {
    private val journal = CommandJournal(file = null)

    private class Method(
        override val kind: MethodKind,
        var available: Availability = Availability.Ready,
        val open: () -> ShellTransport = { FakeTransport() },
    ) : ConnectionMethod {
        var connects = 0
        override suspend fun availability() = available
        override suspend fun connect(interactive: Boolean): ShellTransport {
            connects++
            return open()
        }
    }

    @Test
    fun `takes the first available method`() = runTest {
        val wifi = Method(MethodKind.WIRELESS_DEBUGGING, Availability.NeedsAction(ConnectFailure.NOT_PAIRED))
        val tcp = Method(MethodKind.ADB_TCP, Availability.Unsupported(ConnectFailure.PORT_CLOSED))
        val shizuku = Method(MethodKind.SHIZUKU)
        val manager = ConnectionManager(listOf(wifi, tcp, shizuku), journal) { null }
        assertEquals(ConnectionState.Connected(MethodKind.SHIZUKU, 2000), manager.connect(interactive = true))
    }

    @Test
    fun `manual choice wins even if it is not ready`() = runTest {
        val wifi = Method(MethodKind.WIRELESS_DEBUGGING)
        val root = Method(MethodKind.ROOT) { throw ShellException.ConnectFailed(ConnectFailure.ROOT_DENIED) }
        val manager = ConnectionManager(listOf(wifi, root), journal) { MethodKind.ROOT }
        val state = assertIs<ConnectionState.Failed>(manager.connect(interactive = true))
        assertEquals(ConnectFailure.ROOT_DENIED, state.failure)
        assertEquals(0, wifi.connects)
    }

    @Test
    fun `reason of the best candidate is shown when nothing is ready`() = runTest {
        val manager = ConnectionManager(
            listOf(
                Method(MethodKind.WIRELESS_DEBUGGING, Availability.Unsupported(ConnectFailure.UNSUPPORTED_ANDROID)),
                Method(MethodKind.ADB_TCP, Availability.NeedsAction(ConnectFailure.PORT_CLOSED)),
            ),
            journal,
        ) { null }
        assertEquals(ConnectFailure.PORT_CLOSED, assertIs<ConnectionState.Failed>(manager.connect(true)).failure)
    }

    @Test
    fun `open port with a foreign uid is not a connection`() = runTest {
        val transport = FakeTransport(uid = "10123")
        val manager = ConnectionManager(listOf(Method(MethodKind.ADB_TCP) { transport }), journal) { null }
        assertEquals(ConnectFailure.WRONG_UID, assertIs<ConnectionState.Failed>(manager.connect(true)).failure)
        assertFalse(transport.isOpen)
    }

    @Test
    fun `nothing connects before the owner asks and after they disconnect`() = runTest {
        val method = Method(MethodKind.ROOT)
        val manager = ConnectionManager(listOf(method), journal) { null }
        val error = assertFailsWith<ShellException.ConnectFailed> { manager.run(ShellCommand.read("id")) }
        assertEquals(ConnectFailure.NOT_CONNECTED, error.failure)
        manager.connect(interactive = true)
        manager.disconnect()
        assertFailsWith<ShellException.ConnectFailed> { manager.run(ShellCommand.read("id")) }
        assertEquals(ConnectionState.Idle, manager.state.value)
        assertEquals(1, method.connects)
    }

    @Test
    fun `reconnects by itself after a break`() = runTest {
        val opened = mutableListOf<FakeTransport>()
        val method = Method(MethodKind.WIRELESS_DEBUGGING) { FakeTransport().also { opened += it } }
        val manager = ConnectionManager(listOf(method), journal) { null }
        manager.connect(interactive = true)
        opened.single().close()
        manager.refreshState()
        assertEquals(ConnectionState.Idle, manager.state.value)
        assertEquals("ok", manager.run(ShellCommand.read("ls")).stdout)
        assertIs<ConnectionState.Connected>(manager.state.value)
        assertEquals(2, method.connects)
    }
}

class PersistentBindingTest {
    /** Телефон, где работают только нужные команды `settings` и `pm grant`. */
    private class Phone(var expiry: String?, val refuses: Boolean = false) : ShellExecutor {
        var granted = false
        val commands = mutableListOf<String>()
        override suspend fun run(command: ShellCommand): ShellResult {
            commands += command.text
            if (command.mutating && refuses) return ShellResult(255, "", "java.lang.SecurityException: Permission denial")
            val words = command.text.split(' ')
            when {
                command.text.startsWith("settings get") -> return ShellResult(0, "${expiry ?: "null"}\n", "")
                command.text.startsWith("settings put") -> expiry = words.last().trim('\'')
                command.text.startsWith("settings delete") -> expiry = null
                command.text.startsWith("pm grant") -> granted = true
            }
            return ShellResult(0, "", "")
        }

        override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit) = error("unused")
    }

    private class Backup : KeyExpiryBackup {
        override var isSaved = false
        override var previous: Long? = null
        override fun save(previous: Long?) { isSaved = true; this.previous = previous }
        override fun clear() { isSaved = false; previous = null }
    }

    private fun binding(phone: Phone, backup: Backup = Backup()) =
        PersistentBinding(phone, PackageName.of("ru.antikiller.app"), userId = 0, backup) { phone.granted }

    @Test
    fun `grants the permission to itself and checks it`() = runTest {
        val phone = Phone(expiry = null)
        assertTrue(binding(phone).grantSecureSettings())
        assertEquals(listOf("pm grant --user 0 ru.antikiller.app android.permission.WRITE_SECURE_SETTINGS"), phone.commands)
        assertFalse(binding(Phone(expiry = null, refuses = true)).grantSecureSettings())
    }

    @Test
    fun `expiry is switched off and returned to an unset value`() = runTest {
        val phone = Phone(expiry = null)
        val backup = Backup()
        assertTrue(binding(phone, backup).disableKeyExpiry())
        assertEquals("0", phone.expiry)
        assertTrue(binding(phone, backup).restoreKeyExpiry())
        assertNull(phone.expiry)
        assertFalse(backup.isSaved)
    }

    @Test
    fun `second run does not overwrite the saved value`() = runTest {
        val phone = Phone(expiry = "604800000")
        val backup = Backup()
        binding(phone, backup).disableKeyExpiry()
        phone.expiry = "5"
        binding(phone, backup).disableKeyExpiry()
        assertEquals(604800000, backup.previous)
        assertTrue(binding(phone, backup).restoreKeyExpiry())
        assertEquals("604800000", phone.expiry)
    }

    @Test
    fun `refused change is not a success`() = runTest {
        assertFalse(binding(Phone(expiry = "100", refuses = true)).disableKeyExpiry())
    }

    @Test
    fun `foreign lines around a value are ignored`() {
        assertEquals(0, PersistentBinding.parseSetting("WARNING: linker: something\n0\n"))
        assertNull(PersistentBinding.parseSetting("null\n"))
        assertNull(PersistentBinding.parseSetting(""))
        assertEquals(10, parseCurrentUser("WARNING\r\n10\r\n"))
        assertNull(parseCurrentUser("error"))
    }
}

class AdbPairingTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val journal = CommandJournal(file = null)
    private val store by lazy { StrictKeyStore(File(temp.root, "key")) }

    private fun pairing(action: suspend (Int, String, String) -> Unit) = AdbPairing(store, journal, "AntiKiller", action)

    @Test
    fun `code is cleaned before use`() {
        assertEquals("123456", AdbPairing.normalizeCode(" 123 456\n"))
        assertEquals("123456", AdbPairing.normalizeCode("123-456"))
        assertEquals("123456", AdbPairing.normalizeCode("١٢٣٤٥٦"))
        assertNull(AdbPairing.normalizeCode("12345"))
        assertNull(AdbPairing.normalizeCode("12345a"))
        assertNull(AdbPairing.normalizeCode(""))
    }

    @Test
    fun `successful pairing is remembered`() = runTest {
        assertEquals(PairingResult.Paired, pairing { port, code, _ -> assertEquals(5 to "123456", port to code) }.pair(5, "123 456"))
        assertTrue(store.isPaired)
    }

    @Test
    fun `failed pairing leaves no trace and no code in the journal`() = runTest {
        val result = pairing { _, _, _ -> throw IOException("Invalid SPAKE2 message") }.pair(5, "654321")
        assertEquals(PairingFailure.WRONG_CODE_OR_EXPIRED, assertIs<PairingResult.Failed>(result).failure)
        assertFalse(store.isPaired)
        assertFalse(journal.entries.value.any { "654321" in it.toString() })
    }

    @Test
    fun `hanging pairing ends by itself`() = runTest {
        val result = pairing { _, _, _ -> awaitCancellation() }.pair(5, "654321")
        assertEquals(PairingFailure.TIMED_OUT, assertIs<PairingResult.Failed>(result).failure)
    }
}
