package ru.antikiller.app.journal

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.antikiller.app.R
import java.io.File

object TextShare {

    /** Отдаёт текстовый файл. Уходит он только туда, куда выберет владелец. */
    suspend fun share(context: Context, fileName: String, subject: String, text: suspend () -> String) {
        val file = withContext(Dispatchers.IO) { File(context.cacheDir, "shared").apply { mkdirs() }.resolve(fileName).apply { writeText(text()) } }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.journal_share)))
    }
}
