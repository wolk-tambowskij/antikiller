package ru.antikiller.app.journal

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.antikiller.adb.journal.JournalEntry
import ru.antikiller.app.BuildConfig
import ru.antikiller.app.R
import ru.antikiller.app.ui.labelRes
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object JournalExport {

    /** Отдаёт журнал текстовым файлом. Уходит он только туда, куда выберет владелец. */
    suspend fun share(context: Context, entries: List<JournalEntry>) {
        val file = withContext(Dispatchers.IO) {
            File(context.cacheDir, "shared").apply { mkdirs() }
                .resolve("antikiller-journal.txt")
                .apply { writeText(text(context, entries)) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.journal_export_title))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.journal_share)))
    }

    fun text(context: Context, entries: List<JournalEntry>): String = buildString {
        appendLine(context.getString(R.string.journal_export_title))
        appendLine(context.getString(R.string.journal_export_app, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
        appendLine(
            context.getString(R.string.journal_export_phone, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
        )
        appendLine(context.getString(R.string.journal_export_build, Build.FINGERPRINT))
        entries.forEach { entry ->
            appendLine()
            append(formatTime(entry.timeMillis)).append("  ")
            val event = entry.event
            if (event != null) {
                append(context.getString(event.labelRes))
                entry.detail?.let { append(": ").append(it) }
                appendLine()
                return@forEach
            }
            append("$ ").appendLine(entry.command)
            append(entry.exitCode?.let { context.getString(R.string.journal_exit_code, it) } ?: "—")
            append(", ").append(context.getString(R.string.journal_duration, entry.durationMillis))
            if (entry.mutating) append(", ").append(context.getString(R.string.journal_changes))
            appendLine()
            entry.error?.let { appendLine(context.getString(R.string.journal_error, it)) }
            if (entry.stdout.isNotEmpty()) appendLine(entry.stdout.trimEnd())
            if (entry.truncated) appendLine("[" + context.getString(R.string.journal_truncated, entry.stdoutBytes) + "]")
            if (entry.stderr.isNotEmpty()) appendLine("stderr: " + entry.stderr.trimEnd())
        }
    }

    /** Одинаковый на всех телефонах вид даты: по журналу ищут время с точностью до секунды. */
    fun formatTime(millis: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(millis))
}
