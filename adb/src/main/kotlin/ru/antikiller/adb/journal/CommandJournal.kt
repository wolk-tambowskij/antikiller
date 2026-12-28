package ru.antikiller.adb.journal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.antikiller.adb.shell.ShellCommand
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

/** Событие, которое не является командой, но нужно, чтобы понять журнал без компьютера. */
enum class JournalEvent {
    CONNECT_STARTED,
    CONNECTED,
    CONNECT_FAILED,
    DISCONNECTED_BY_OWNER,
    PAIRING_PORT_FOUND,
    PAIRED,
    PAIRING_FAILED,
    CONNECT_PORT_FOUND,
    WIRELESS_DEBUGGING_ENABLED,
    RESTORE_SCHEDULED,
    RESTORE_STARTED,
}

@Serializable
data class JournalEntry(
    val id: Long,
    val timeMillis: Long,
    val command: String? = null,
    val mutating: Boolean = false,
    val exitCode: Int? = null,
    val stdout: String = "",
    /** Полный размер вывода в байтах; больше длины [stdout], если вывод обрезан. */
    val stdoutBytes: Long = 0,
    val stderr: String = "",
    val durationMillis: Long = 0,
    val error: String? = null,
    val event: JournalEvent? = null,
    val detail: String? = null,
) {
    val truncated: Boolean get() = stdoutBytes > stdout.toByteArray().size
}

/**
 * Журнал команд. Живёт в файле приложения (по записи JSON на строку), переживает перезапуск, чтобы
 * владелец мог отправить его и после перезагрузки телефона. Код сопряжения сюда не пишется.
 */
class CommandJournal(
    private val file: File?,
    private val maxEntries: Int = 300,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val nextId = AtomicLong(1)
    private var linesInFile = 0
    private val state = MutableStateFlow(load())

    /** Записи по возрастанию времени. */
    val entries: StateFlow<List<JournalEntry>> = state

    fun command(
        command: ShellCommand,
        duration: Duration,
        exitCode: Int?,
        stdout: String,
        stdoutBytes: Long,
        stderr: String,
        error: String?,
    ) = add(
        JournalEntry(
            id = nextId.getAndIncrement(),
            timeMillis = now(),
            command = command.text,
            mutating = command.mutating,
            exitCode = exitCode,
            stdout = stdout.take(MAX_OUTPUT_CHARS),
            stdoutBytes = stdoutBytes,
            stderr = stderr.take(MAX_OUTPUT_CHARS),
            durationMillis = duration.inWholeMilliseconds,
            error = error,
        ),
    )

    fun event(event: JournalEvent, detail: String? = null) = add(
        JournalEntry(id = nextId.getAndIncrement(), timeMillis = now(), event = event, detail = detail),
    )

    @Synchronized
    fun clear() {
        state.value = emptyList()
        linesInFile = 0
        file?.delete()
    }

    @Synchronized
    private fun add(entry: JournalEntry) {
        val updated = (state.value + entry).takeLast(maxEntries)
        state.value = updated
        val target = file ?: return
        // Не удалось записать на диск: журнал в памяти всё равно работает.
        runCatching {
            target.parentFile?.mkdirs()
            if (linesInFile >= maxEntries * 2) {
                val fresh = File(target.path + ".tmp")
                fresh.writeText(updated.joinToString("") { json.encodeToString(it) + "\n" })
                if (!fresh.renameTo(target)) fresh.delete()
                linesInFile = updated.size
            } else {
                target.appendText(json.encodeToString(entry) + "\n")
                linesInFile++
            }
        }
    }

    private fun load(): List<JournalEntry> {
        val lines = runCatching { file?.takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty()
        linesInFile = lines.size
        // Запись могла оборваться при выключении телефона: начинаем с новой строки, чтобы следующая
        // запись не склеилась с обрывком, а сам обрывок пропускаем.
        runCatching { file?.takeIf { it.length() > 0 && !it.endsWithNewline() }?.appendText("\n") }
        val entries = lines.mapNotNull { runCatching { json.decodeFromString<JournalEntry>(it) }.getOrNull() }
            .takeLast(maxEntries)
        nextId.set((entries.maxOfOrNull { it.id } ?: 0) + 1)
        return entries
    }

    private fun File.endsWithNewline(): Boolean =
        RandomAccessFile(this, "r").use { it.seek(it.length() - 1); it.read() == '\n'.code }

    companion object {
        const val MAX_OUTPUT_CHARS = 8_000
    }
}
