package ru.antikiller.adb.shell

import java.io.ByteArrayOutputStream

/** Копит байты до предела и только в конце превращает их в текст, чтобы не портить кириллицу. */
internal class CappedBuffer(private val limit: Int) {
    private val buffer = ByteArrayOutputStream()
    var total = 0L
        private set
    val truncated: Boolean get() = total > buffer.size()

    @Synchronized
    fun append(bytes: ByteArray, offset: Int, length: Int) {
        total += length
        val room = limit - buffer.size()
        if (room > 0) buffer.write(bytes, offset, minOf(room, length))
    }

    @Synchronized
    fun reset() {
        buffer.reset()
        total = 0
    }

    @Synchronized
    fun text(): String = String(buffer.toByteArray(), Charsets.UTF_8)
}

/** Режет поток байтов на строки; `\r\n` и `\n` равнозначны. */
internal class LineSplitter(private val onLine: (String) -> Unit) {
    private val pending = ByteArrayOutputStream()

    fun append(bytes: ByteArray, offset: Int, length: Int) {
        var start = offset
        for (i in offset until offset + length) {
            if (bytes[i] == NEWLINE) {
                pending.write(bytes, start, i - start)
                emit()
                start = i + 1
            }
        }
        pending.write(bytes, start, offset + length - start)
    }

    /** Последняя строка без перевода строки. */
    fun finish() {
        if (pending.size() > 0) emit()
    }

    private fun emit() {
        val line = String(pending.toByteArray(), Charsets.UTF_8).removeSuffix("\r")
        pending.reset()
        onLine(line)
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
    }
}
