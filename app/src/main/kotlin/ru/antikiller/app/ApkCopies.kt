package ru.antikiller.app

import android.util.Base64
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.minutes

/** Копии APK, которые самому приложению читать нельзя: забираются через подключение и сразу удаляются. */
class ApkCopies(private val directory: File) {

    /** @throws IOException если файл не прочитал и shell */
    suspend fun <T> use(files: List<File>, shell: ShellExecutor, action: suspend (List<File>) -> T): T {
        directory.deleteRecursively()
        directory.mkdirs()
        return try {
            action(files.mapIndexed { index, file -> File(directory, "$index.apk").also { copy(file, it, shell) } })
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun copy(from: File, to: File, shell: ShellExecutor) = to.outputStream().buffered().use { output ->
        val command = ShellCommand.read("base64 ${shellQuote(from.path)}", TIMEOUT)
        val result = shell.stream(command) { line -> output.write(Base64.decode(line, Base64.DEFAULT)) }
        if (result.exitCode != 0) throw IOException("cannot read $from: ${result.stderr.take(200)}")
    }

    private companion object {
        val TIMEOUT = 5.minutes
    }
}
