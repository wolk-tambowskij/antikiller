package ru.antikiller.adb

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.kadb.KadbTransport
import ru.antikiller.adb.key.StrictKeyStore
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.QueuedShellExecutor
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** Исполнитель команд целиком: Kadb, протокол ADB, очередь, повтор, журнал. */
class KadbShellTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val servers = mutableListOf<FakeAdbd>()
    private val journal = CommandJournal(file = null)
    private val time = TestTimeSource()

    @BeforeTest
    fun key() = StrictKeyStore(File(temp.root, "adb_key")).install()

    @AfterTest
    fun stop() = servers.forEach { it.close() }

    private fun adbd(auth: FakeAdbd.Auth = FakeAdbd.Auth.NONE, handler: FakeAdbd.Session.(String) -> Unit) =
        FakeAdbd(auth = auth, handler = handler).also { servers += it }

    private fun executor(adbd: FakeAdbd) = QueuedShellExecutor(journal, time) {
        KadbTransport.connect(adbd.port, 5.seconds, ConnectFailure.AUTH_NOT_CONFIRMED)
    }

    @Test
    fun `returns exit code, stdout and stderr separately`() = runBlocking {
        val shell = executor(adbd { stdout("out\n"); stderr("err\n"); exit(7) })
        val result = shell.run(ShellCommand.read("something"))
        assertEquals(7, result.exitCode)
        assertEquals("out\n", result.stdout)
        assertEquals("err\n", result.stderr)
    }

    @Test
    fun `cyrillic split between packets stays intact`() = runBlocking {
        val bytes = "Привет\nмир\n".toByteArray()
        val shell = executor(adbd { bytes.forEach { stdout(byteArrayOf(it)) }; exit(0) })
        assertEquals("Привет\nмир\n", shell.run(ShellCommand.read("a")).stdout)
        val lines = mutableListOf<String>()
        shell.stream(ShellCommand.read("a"), lines::add)
        assertEquals(listOf("Привет", "мир"), lines)
    }

    @Test
    fun `megabytes are streamed line by line`() = runBlocking {
        val line = "x".repeat(99) + "\n"
        val shell = executor(adbd { repeat(60) { stdout(line.repeat(1_000)) }; stdout("tail"); exit(0) })
        var count = 0
        var last = ""
        val result = shell.stream(ShellCommand.read("dumpsys package")) { count++; last = it }
        assertEquals(60_001, count)
        assertEquals("tail", last)
        assertEquals("", result.stdout)
        val entry = journal.entries.value.last()
        assertTrue(entry.truncated)
        assertEquals(6_000_004, entry.stdoutBytes)
    }

    @Test
    fun `read command is repeated once after a break`() = runBlocking {
        val calls = AtomicInteger()
        val adbd = adbd { if (calls.incrementAndGet() == 1) { stdout("half"); dropConnection() } else { stdout("whole"); exit(0) } }
        assertEquals("whole", executor(adbd).run(ShellCommand.read("cat")).stdout)
        assertEquals(2, calls.get())
        assertEquals(2, adbd.connections.get())
    }

    @Test
    fun `read command is repeated only once`() = runBlocking {
        val adbd = adbd { dropConnection() }
        assertFailsWith<ShellException.ConnectionLost> { executor(adbd).run(ShellCommand.read("cat")) }
        assertEquals(2, adbd.commands.size)
    }

    @Test
    fun `changing command is never repeated after a break`() = runBlocking {
        val adbd = adbd { dropConnection() }
        val error = assertFailsWith<ShellException.ConnectionLost> { executor(adbd).run(ShellCommand.change("pm disable-user x")) }
        assertTrue(error.outcomeUnknown)
        assertEquals(listOf("pm disable-user x"), adbd.commands.toList())
    }

    @Test
    fun `stream is not repeated when lines were already delivered`() = runBlocking {
        val adbd = adbd { stdout("one\n"); dropConnection() }
        val lines = mutableListOf<String>()
        assertFailsWith<ShellException.ConnectionLost> { executor(adbd).stream(ShellCommand.read("dumpsys"), lines::add) }
        assertEquals(listOf("one"), lines)
        assertEquals(1, adbd.commands.size)
    }

    @Test
    fun `timeout stops a hanging command and the next one works`() = runBlocking {
        val adbd = adbd { if (it == "hang") hang() else { stdout("ok"); exit(0) } }
        val shell = executor(adbd)
        val error = assertFailsWith<ShellException.TimedOut> { shell.run(ShellCommand.read("hang", timeout = 300.milliseconds)) }
        assertFalse(error.outcomeUnknown)
        val change = assertFailsWith<ShellException.TimedOut> { shell.run(ShellCommand.change("hang", timeout = 300.milliseconds)) }
        assertTrue(change.outcomeUnknown)
        assertEquals("ok", shell.run(ShellCommand.read("next")).stdout)
    }

    @Test
    fun `dead idle connection is noticed before a changing command`() = runBlocking {
        val adbd = adbd { stdout("ok"); exit(0) }
        val shell = executor(adbd)
        shell.run(ShellCommand.read("first"))
        time += 1.seconds * 60
        adbd.dropConnections()
        assertEquals("ok", shell.run(ShellCommand.change("settings put a b c")).stdout)
        assertEquals(1, adbd.commands.count { it == "settings put a b c" })
    }

    @Test
    fun `idle connection is probed before a changing command`() = runBlocking {
        val adbd = adbd { exit(0) }
        val shell = executor(adbd)
        shell.run(ShellCommand.change("one"))
        shell.run(ShellCommand.change("two"))
        time += 1.seconds * 60
        shell.run(ShellCommand.change("three"))
        assertEquals(listOf("one", "two", "true", "three"), adbd.commands.toList())
    }

    @Test
    fun `commands do not overlap`() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val shell = executor(adbd {
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            Thread.sleep(20)
            active.decrementAndGet()
            exit(0)
        })
        (1..8).map { n -> async { shell.run(ShellCommand.read("c$n")) } }.awaitAll()
        assertEquals(1, peak.get())
        assertEquals(8, journal.entries.value.size)
    }

    @Test
    fun `closed port is reported as such`() = runBlocking {
        val adbd = adbd { }
        adbd.close()
        val error = assertFailsWith<ShellException.ConnectFailed> { executor(adbd).run(ShellCommand.read("id")) }
        assertEquals(ConnectFailure.PORT_CLOSED, error.failure)
        assertNull(journal.entries.value.last().exitCode)
    }

    @Test
    fun `adb over tcp waits for the key to be confirmed`() = runBlocking {
        val shell = executor(adbd(FakeAdbd.Auth.ACCEPT_PUBLIC_KEY) { stdout("2000\n"); exit(0) })
        assertEquals("2000\n", shell.run(ShellCommand.read("id -u")).stdout)
    }

    @Test
    fun `unconfirmed key does not hang forever`() = runBlocking {
        val adbd = adbd(FakeAdbd.Auth.NEVER_CONFIRM) { }
        val error = assertFailsWith<ShellException.ConnectFailed> {
            KadbTransport.connect(adbd.port, 500.milliseconds, ConnectFailure.AUTH_NOT_CONFIRMED)
        }
        assertEquals(ConnectFailure.AUTH_NOT_CONFIRMED, error.failure)
    }
}
