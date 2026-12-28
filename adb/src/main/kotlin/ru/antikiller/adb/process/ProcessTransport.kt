package ru.antikiller.adb.process

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import ru.antikiller.adb.shell.OutputSink
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellTransport
import ru.antikiller.adb.shell.cancellableBlocking
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Shell через отдельный процесс на каждую команду: `su -c <команда>`. */
class ProcessTransport(
    private val prefix: List<String>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ShellTransport {

    @Volatile
    override var isOpen: Boolean = true
        private set

    override suspend fun exec(command: String, sink: OutputSink): Int {
        val running = AtomicReference<Process?>()
        return cancellableBlocking(dispatcher, onCancel = { running.get()?.destroy() }) {
            if (!isOpen) throw ShellException.ConnectionLost(null)
            val process = try {
                ProcessBuilder(prefix + command).start()
            } catch (e: IOException) {
                throw ShellException.ConnectionLost(e)
            }
            running.set(process)
            process.outputStream.close()
            val errors = thread(name = "shell-stderr") { process.errorStream.copyTo(sink::stderr) }
            process.inputStream.copyTo(sink::stdout)
            errors.join()
            process.waitFor()
        }
    }

    override fun close() {
        isOpen = false
    }
}

/** Чтение до конца; обрыв потока при завершении процесса это тоже конец. */
internal fun InputStream.copyTo(consume: (ByteArray, Int, Int) -> Unit) {
    val buffer = ByteArray(16 * 1024)
    try {
        while (true) {
            val read = read(buffer)
            if (read < 0) return
            consume(buffer, 0, read)
        }
    } catch (_: IOException) {
        return
    }
}
