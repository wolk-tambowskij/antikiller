package ru.antikiller.adb.platform

import android.os.ParcelFileDescriptor
import ru.antikiller.adb.process.copyTo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Создаётся в процессе Shizuku через отражение: имя класса и пустой конструктор менять нельзя. */
class ShellUserService : IShellService.Stub() {

    private class Running(val process: Process, val pumps: List<Thread>)

    private val running = ConcurrentHashMap<Int, Running>()
    private val ids = AtomicInteger(1)

    override fun destroy() {
        exitProcess(0)
    }

    override fun start(command: String, stdout: ParcelFileDescriptor, stderr: ParcelFileDescriptor): Int {
        val process = ProcessBuilder("sh", "-c", command).start()
        process.outputStream.close()
        val pumps = listOf(process.inputStream to stdout, process.errorStream to stderr).map { (source, target) ->
            thread {
                ParcelFileDescriptor.AutoCloseOutputStream(target).use { sink ->
                    runCatching { source.copyTo { bytes, offset, length -> sink.write(bytes, offset, length) } }
                }
            }
        }
        val id = ids.getAndIncrement()
        running[id] = Running(process, pumps)
        return id
    }

    override fun waitFor(id: Int): Int {
        val entry = running[id] ?: return -1
        return try {
            entry.pumps.forEach { it.join() }
            entry.process.waitFor()
        } finally {
            running.remove(id)
        }
    }

    override fun kill(id: Int) {
        running.remove(id)?.process?.destroy()
    }
}
