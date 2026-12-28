package ru.antikiller.adb

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.adb.process.ProcessTransport
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.QueuedShellExecutor
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.shellQuote
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

class ShellBasicsTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `package names are checked before use`() {
        listOf("android", "com.pri.screenoff.killer", "ru.oneme.app", "com.whatsapp.w4b", "a.B_9")
            .forEach { assertEquals(it, PackageName.parse(it)?.value) }
        listOf(
            "", ".", "a.", ".a", "a..b", "1a.b", "a.1b", "a b", "a;reboot", "a\$(reboot)", "a`b`", "a'b", "a\nb", "a\n",
            "пакет.имя", "a".repeat(256),
        ).forEach { assertNull(PackageName.parse(it), "accepted: $it") }
    }

    /** Кавычки проверяет настоящий sh, а не сравнение строк. */
    @Test
    fun `quoting survives a real shell`() = runBlocking {
        assumeSh()
        val shell = QueuedShellExecutor(CommandJournal(null)) { ProcessTransport(listOf("sh", "-c")) }
        listOf("com.whatsapp.w4b;0#ru.oneme.app;0", "it's", "''", "\$HOME `id` \$(id) \\ \" * ?", "две\nстроки", "").forEach {
            assertEquals(it, shell.run(ShellCommand.read("printf %s ${shellQuote(it)}")).stdout)
        }
    }

    @Test
    fun `process transport returns everything a command prints`() = runBlocking {
        assumeSh()
        val shell = QueuedShellExecutor(CommandJournal(null)) { ProcessTransport(listOf("sh", "-c")) }
        val result = shell.run(ShellCommand.read("echo out; echo err >&2; exit 3"))
        assertEquals(Triple(3, "out\n", "err\n"), Triple(result.exitCode, result.stdout, result.stderr))
    }

    @Test
    fun `process transport obeys the timeout even when a child keeps the pipe`() = runBlocking {
        assumeSh()
        val shell = QueuedShellExecutor(CommandJournal(null)) { ProcessTransport(listOf("sh", "-c")) }
        val spent = measureTime {
            assertFailsWith<ShellException.TimedOut> { shell.run(ShellCommand.read("sleep 5; echo done", timeout = 200.milliseconds)) }
        }
        assertTrue(spent < 2_000.milliseconds, "$spent")
    }

    @Test
    fun `output over the limit is cut and marked`() = runBlocking {
        assumeSh()
        val shell = QueuedShellExecutor(CommandJournal(null), maxOutputBytes = 10) { ProcessTransport(listOf("sh", "-c")) }
        val result = shell.run(ShellCommand.read("printf 1234567890abc"))
        assertEquals("1234567890", result.stdout)
        assertTrue(result.truncated)
    }

    @Test
    fun `journal survives a restart and a broken line`() {
        val file = File(temp.root, "journal.jsonl")
        CommandJournal(file).apply {
            event(JournalEvent.CONNECTED, "привет")
            event(JournalEvent.PAIRED)
        }
        file.appendText("{\"id\":3,\"timeMi")
        val reopened = CommandJournal(file)
        assertEquals(listOf(JournalEvent.CONNECTED, JournalEvent.PAIRED), reopened.entries.value.map { it.event })
        reopened.event(JournalEvent.CONNECT_FAILED)
        assertEquals(listOf(1L, 2L, 3L), reopened.entries.value.map { it.id })
        // Новая запись не должна склеиться с недописанной строкой.
        assertEquals(3, CommandJournal(file).entries.value.size)
    }

    @Test
    fun `journal does not grow without end`() {
        val file = File(temp.root, "journal.jsonl")
        val journal = CommandJournal(file, maxEntries = 10)
        repeat(95) { journal.event(JournalEvent.CONNECTED, "$it") }
        assertEquals(10, journal.entries.value.size)
        assertTrue(file.readLines().size <= 20)
        assertEquals("94", CommandJournal(file, maxEntries = 10).entries.value.last().detail)
        journal.clear()
        assertTrue(CommandJournal(file).entries.value.isEmpty())
    }

    private fun assumeSh() = assumeTrue("no sh here", File("/bin/sh").exists())
}
