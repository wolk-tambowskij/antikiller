package ru.antikiller.app.codes

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.antikiller.analyzer.codes.PackageReport
import java.io.File
import java.io.IOException

/** Сохранённый результат поиска. */
@Serializable
data class SavedScan(
    /** Прошивка и версия AntiKiller: после обновления любого из них разбор начинается заново. */
    val key: String,
    val reports: List<PackageReport>,
    /** false: поиск остановлен раньше времени. */
    val isComplete: Boolean,
    /** Был ли доступен shell: с ним читается больше. */
    val hadShell: Boolean,
)

class ScanCache(private val file: File, private val key: String) {

    /** @return null, если сохранённого нет, оно повреждено или сделано на другой прошивке */
    fun load(): SavedScan? = try {
        JSON.decodeFromString<SavedScan>(file.readText()).takeIf { it.key == key }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    fun save(reports: List<PackageReport>, isComplete: Boolean, hadShell: Boolean): SavedScan {
        val scan = SavedScan(key, reports, isComplete, hadShell)
        val fresh = File(file.path + ".new")
        fresh.writeText(JSON.encodeToString(scan))
        if (!fresh.renameTo(file)) throw IOException("cannot replace $file")
        return scan
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
