package ru.antikiller.adb.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.journal.CommandJournal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Очередь команд поверх одного подключения: по одной за раз, с тайм-аутом, записью в журнал и
 * одной попыткой переподключения.
 *
 * После обрыва повторяется только читающая команда. Для меняющей возвращается исключение с
 * [ShellException.outcomeUnknown], решать дальше должен тот, кто умеет прочитать состояние. Чтобы
 * это случалось реже, перед меняющей командой простоявшее подключение проверяется командой `true`.
 */
class QueuedShellExecutor(
    private val journal: CommandJournal,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val maxOutputBytes: Int = 4 * 1024 * 1024,
    private val idleBeforeProbe: Duration = 5.seconds,
    private val connector: suspend () -> ShellTransport,
) : ShellExecutor {

    private val queue = Mutex()

    @Volatile
    private var transport: ShellTransport? = null
    private var lastSuccess = timeSource.markNow()

    val isConnected: Boolean get() = transport?.isOpen == true

    /** Подключается заранее, если связи ещё нет. */
    suspend fun connect() = queue.withLock { obtain(); Unit }

    /** Закрывает связь. Выполняющаяся команда получит обрыв. */
    fun disconnect() {
        transport?.let { runCatching { it.close() } }
        transport = null
    }

    override suspend fun run(command: ShellCommand): ShellResult {
        val out = CappedBuffer(maxOutputBytes)
        val err = CappedBuffer(maxOutputBytes)
        val sink = object : GuardedSink() {
            override fun onStdout(bytes: ByteArray, offset: Int, length: Int) = out.append(bytes, offset, length)
            override fun onStderr(bytes: ByteArray, offset: Int, length: Int) = err.append(bytes, offset, length)
        }
        return journaled(command, out, err) {
            val code = execute(command, sink, canReplay = { out.reset(); err.reset(); true })
            ShellResult(code, out.text(), err.text(), out.truncated || err.truncated)
        }
    }

    override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit): ShellResult {
        // В журнал попадает начало вывода, целиком он не хранится нигде.
        val head = CappedBuffer(CommandJournal.MAX_OUTPUT_CHARS)
        val err = CappedBuffer(maxOutputBytes)
        val lines = LineSplitter(onLine)
        val sink = object : GuardedSink() {
            override fun onStdout(bytes: ByteArray, offset: Int, length: Int) {
                head.append(bytes, offset, length)
                lines.append(bytes, offset, length)
            }

            override fun onStderr(bytes: ByteArray, offset: Int, length: Int) = err.append(bytes, offset, length)
        }
        return journaled(command, head, err) {
            // Строки уже отданы: повтор прислал бы их второй раз.
            val code = execute(command, sink, canReplay = { head.total == 0L })
            lines.finish()
            ShellResult(code, stdout = "", stderr = err.text(), truncated = err.truncated)
        }
    }

    private suspend fun execute(command: ShellCommand, sink: GuardedSink, canReplay: () -> Boolean): Int =
        try {
            var replayed = false
            var code: Int? = null
            while (code == null) {
                val current = if (command.mutating) obtainProbed() else obtain()
                try {
                    code = execOnce(current, command, sink)
                } catch (e: ShellException.ConnectionLost) {
                    drop(current)
                    if (command.mutating) throw ShellException.ConnectionLost(e.cause, outcomeUnknown = true)
                    if (replayed || !canReplay()) throw e
                    replayed = true
                }
            }
            code
        } finally {
            sink.closed = true
        }

    private suspend fun execOnce(current: ShellTransport, command: ShellCommand, sink: OutputSink): Int =
        // withTimeoutOrNull, а не withTimeout: чужой тайм-аут вызывающего кода это отмена, а не наш случай.
        try {
            withTimeoutOrNull(command.timeout) { current.exec(command.text, sink) }
                ?.also { lastSuccess = timeSource.markNow() }
                ?: throw ShellException.TimedOut(command.timeout, outcomeUnknown = command.mutating)
        } catch (e: ShellException.TimedOut) {
            drop(current)
            throw e
        } catch (e: CancellationException) {
            // Команда прервана посередине: подключение в неизвестном состоянии.
            drop(current)
            throw e
        }

    private suspend fun obtain(): ShellTransport {
        transport?.let { if (it.isOpen) return it else drop(it) }
        return connector().also {
            transport = it
            lastSuccess = timeSource.markNow()
        }
    }

    private suspend fun obtainProbed(): ShellTransport {
        val current = obtain()
        if (lastSuccess.elapsedNow() < idleBeforeProbe) return current
        return try {
            execOnce(current, PROBE, IgnoringSink)
            current
        } catch (_: ShellException.ConnectionLost) {
            drop(current)
            obtain()
        } catch (_: ShellException.TimedOut) {
            obtain()
        }
    }

    private fun drop(stale: ShellTransport) {
        runCatching { stale.close() }
        if (transport === stale) transport = null
    }

    private suspend fun journaled(
        command: ShellCommand,
        out: CappedBuffer,
        err: CappedBuffer,
        block: suspend () -> ShellResult,
    ): ShellResult = queue.withLock {
        val started = timeSource.markNow()
        try {
            block().also {
                journal.command(command, started.elapsedNow(), it.exitCode, out.text(), out.total, err.text(), error = null)
            }
        } catch (e: ShellException) {
            journal.command(command, started.elapsedNow(), exitCode = null, out.text(), out.total, err.text(), error = e.message)
            throw e
        }
    }

    /** После тайм-аута зависший поток может дописать вывод: он уже никому не нужен. */
    private abstract class GuardedSink : OutputSink {
        @Volatile
        var closed = false

        abstract fun onStdout(bytes: ByteArray, offset: Int, length: Int)
        abstract fun onStderr(bytes: ByteArray, offset: Int, length: Int)

        final override fun stdout(bytes: ByteArray, offset: Int, length: Int) {
            if (!closed) onStdout(bytes, offset, length)
        }

        final override fun stderr(bytes: ByteArray, offset: Int, length: Int) {
            if (!closed) onStderr(bytes, offset, length)
        }
    }

    private object IgnoringSink : OutputSink {
        override fun stdout(bytes: ByteArray, offset: Int, length: Int) = Unit
        override fun stderr(bytes: ByteArray, offset: Int, length: Int) = Unit
    }

    private companion object {
        val PROBE = ShellCommand.read("true", timeout = 5.seconds)
    }
}
