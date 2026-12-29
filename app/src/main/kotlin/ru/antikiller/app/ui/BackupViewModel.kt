package ru.antikiller.app.ui

import android.app.Application
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ru.antikiller.app.R
import ru.antikiller.app.graph
import ru.antikiller.app.lists.ListBackup
import ru.antikiller.app.lists.PhoneList
import ru.antikiller.app.lists.RestorePlan
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Что восстановление изменит в одном списке, словами. */
data class PlanRow(val id: String, val title: String, val add: List<String>, val extra: List<String>, val missing: List<String>)

/** На чём остановилась работа с файлом. */
sealed interface BackupStep {
    /** @param lists сколько списков записано и сколько в них приложений */
    data class Written(val lists: Int, val apps: Int) : BackupStep

    /** Своих отметок нет ни в одном списке. */
    data object NothingToSave : BackupStep
    data object NotWritten : BackupStep

    /** Файл не читается. */
    data object NotRead : BackupStep

    /** Файл прочитан, но это не списки AntiKiller. */
    data object NotOurs : BackupStep

    /** На телефоне нечем выбрать файл. */
    data object NoPicker : BackupStep

    /** @param source с какого телефона файл и когда записан */
    data class Preview(val source: String, val plan: RestorePlan, val rows: List<PlanRow>, val absent: List<String>) : BackupStep
}

/** Сохраняет списки исключений в файл и возвращает их обратно. Где лежит файл, решает владелец. */
class BackupViewModel(private val app: Application) : AndroidViewModel(app) {
    private val center = app.graph.lists
    private val mutableStep = MutableStateFlow<BackupStep?>(null)
    val step: StateFlow<BackupStep?> = mutableStep

    fun close() {
        mutableStep.value = null
    }

    fun noPicker() {
        mutableStep.value = BackupStep.NoPicker
    }

    /** Проверяется до выбора места: иначе там остался бы пустой файл. */
    fun hasMarks(): Boolean {
        val isEmpty = backup { it.id }.lists.all { it.packages.isEmpty() }
        if (isEmpty) mutableStep.value = BackupStep.NothingToSave
        return !isEmpty
    }

    private fun backup(title: (PhoneList) -> String) =
        ListBackup.of(center.lists.value.orEmpty(), "${Build.MANUFACTURER} ${Build.MODEL}", format("yyyy-MM-dd HH:mm"), title)

    fun write(uri: Uri, configuration: Configuration) {
        viewModelScope.launch(Dispatchers.IO) {
            val backup = backup(Texts(configuration)::title)
            mutableStep.value =
                if (put(uri, "$backup")) BackupStep.Written(backup.lists.count { it.packages.isNotEmpty() }, backup.lists.sumOf { it.packages.size })
                else BackupStep.NotWritten
        }
    }

    fun read(uri: Uri, configuration: Configuration) {
        viewModelScope.launch(Dispatchers.IO) {
            val text = get(uri)
            mutableStep.value = if (text == null) BackupStep.NotRead else ListBackup.parse(text)?.let { preview(it, Texts(configuration)) } ?: BackupStep.NotOurs
        }
    }

    fun restore(preview: BackupStep.Preview, isExact: Boolean) {
        close()
        center.restore(preview.plan.edits(isExact))
    }

    private fun preview(backup: ListBackup, texts: Texts): BackupStep.Preview {
        val lists = center.lists.value.orEmpty()
        val plan = RestorePlan.of(backup, lists, texts.names::isInstalled)
        return BackupStep.Preview(
            source = "${backup.phone}, ${backup.created}",
            plan = plan,
            rows = plan.lists.map { row ->
                fun names(packages: Set<String>) = packages.map(texts.names::appName).sortedBy { it.lowercase() }
                PlanRow(row.id, texts.title(lists.first { it.id == row.id }), names(row.add), names(row.extra), row.missing.sorted())
            },
            absent = plan.absent.map { it.title },
        )
    }

    private fun put(uri: Uri, text: String): Boolean = try {
        // «w» у некоторых хранилищ не обрезает прежнее содержимое.
        app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        // Чужое хранилище может ответить чем угодно.
        false
    }

    private fun get(uri: Uri): String? = try {
        app.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = ByteArray(MAX_BYTES)
            var size = 0
            while (size < MAX_BYTES) {
                val read = input.read(bytes, size, MAX_BYTES - size)
                if (read < 0) break
                size += read
            }
            String(bytes, 0, size)
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private inner class Texts(configuration: Configuration) {
        private val context = app.createConfigurationContext(configuration)
        val names = KillerTexts(context)

        fun title(list: PhoneList) = list.spec?.title?.let(names::local) ?: context.getString(R.string.list_battery)
    }

    companion object {
        /** Настоящий файл гораздо меньше. Остальное читать незачем: это не он. */
        private const val MAX_BYTES = 1 shl 20

        private fun format(pattern: String) = SimpleDateFormat(pattern, Locale.ROOT).format(Date())

        fun fileName(): String = "antikiller-lists-${format("yyyy-MM-dd")}.json"
    }
}
