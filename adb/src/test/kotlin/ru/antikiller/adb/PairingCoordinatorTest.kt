package ru.antikiller.adb

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.MdnsEvent
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.PairingCoordinator
import ru.antikiller.adb.connect.PairingState
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.kadb.AdbPairing
import ru.antikiller.adb.kadb.PairingFailure
import ru.antikiller.adb.key.StrictKeyStore
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class PairingCoordinatorTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val events = MutableSharedFlow<MdnsEvent>(extraBufferCapacity = 10)
    private val connected = ConnectionState.Connected(MethodKind.WIRELESS_DEBUGGING, 2000)
    private val journal = CommandJournal(null)

    private fun TestScope.coordinator(pair: suspend (Int, String, String) -> Unit) = PairingCoordinator(
        scope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        search = { events },
        pairing = AdbPairing(StrictKeyStore(File(temp.root, "key")), journal, "AntiKiller", pair),
        journal = journal,
        onPaired = { connected },
    )

    @Test
    fun `wrong code can be corrected while the window is open`() = runTest {
        val coordinator = coordinator { _, code, _ -> if (code != "111111") throw IOException("bad") }
        coordinator.start()
        assertEquals(PairingState.Searching(), coordinator.state.value)
        events.tryEmit(MdnsEvent.Found("a", 37000))
        coordinator.submit("222222")
        assertEquals(PairingState.Ready(37000, PairingFailure.WRONG_CODE_OR_EXPIRED), coordinator.state.value)
        coordinator.submit("111111")
        assertEquals(PairingState.Paired(connected), coordinator.state.value)
    }

    @Test
    fun `reopened window gets a new port`() = runTest {
        val coordinator = coordinator { _, _, _ -> }
        coordinator.start()
        events.tryEmit(MdnsEvent.Found("a", 37000))
        events.tryEmit(MdnsEvent.Lost("a"))
        assertEquals(PairingState.Searching(), coordinator.state.value)
        events.tryEmit(MdnsEvent.Found("b", 37001))
        assertEquals(PairingState.Ready(37001), coordinator.state.value)
    }

    @Test
    fun `closing the window during pairing is noticed after a failure`() = runTest {
        val coordinator = coordinator { _, _, _ -> events.emit(MdnsEvent.Lost("a")); throw IOException("closed") }
        coordinator.start()
        events.tryEmit(MdnsEvent.Found("a", 37000))
        coordinator.submit("123456")
        assertEquals(PairingState.Searching(PairingFailure.WRONG_CODE_OR_EXPIRED), coordinator.state.value)
    }

    @Test
    fun `code without an open window is ignored and stop returns to the start`() = runTest {
        val coordinator = coordinator { _, _, _ -> awaitCancellation() }
        coordinator.submit("123456")
        assertEquals(PairingState.Idle, coordinator.state.value)
        coordinator.start()
        events.tryEmit(MdnsEvent.Found("a", 1))
        coordinator.submit("123456")
        assertEquals(PairingState.Working, coordinator.state.value)
        coordinator.stop()
        assertEquals(PairingState.Idle, coordinator.state.value)
    }
}
