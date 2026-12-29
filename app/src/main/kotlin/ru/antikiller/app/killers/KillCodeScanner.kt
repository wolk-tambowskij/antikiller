package ru.antikiller.app.killers

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.serialization.Serializable
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.ApkFormatException
import ru.antikiller.analyzer.killers.KillCode
import ru.antikiller.analyzer.killers.KillScan
import ru.antikiller.app.ApkCopies
import ru.antikiller.app.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/** Разбор одного приложения. Пустой [code]: само никого не останавливает. */
@Serializable
data class KillCodeReport(val packageName: String, val versionCode: Long, val code: KillCode? = null, val isUnreadable: Boolean = false)

@Serializable
data class SavedKillCode(val key: String = "", val reports: List<KillCodeReport> = emptyList(), val isComplete: Boolean = false) {
    /** Чей код прочитать не удалось: киллер может оказаться и среди них. */
    val unreadable get() = reports.filter { it.isUnreadable }.map { it.packageName }
}

data class KillScanProgress(val done: Int, val total: Int, val packageName: String)

/** Ищет в коде системных приложений остановку чужих приложений без участия владельца. Только читает файлы. */
class KillCodeScanner(private val context: Context) {
    private val packages: PackageManager = context.packageManager
    private val copies = ApkCopies(File(context.cacheDir, "killer-apk"))
    private val key = "${Build.FINGERPRINT}|${BuildConfig.VERSION_NAME}|${BuildConfig.VERSION_CODE}"
    private val saved = SavedValue(File(context.filesDir, "killers/code.json"), SavedKillCode.serializer(), SavedKillCode())

    /** Сохранённое на другой прошивке или другой версией приложения уже не годится. */
    fun result(): SavedKillCode = saved.value.takeIf { it.key == key } ?: SavedKillCode()

    suspend fun scan(shell: ShellExecutor?, onProgress: (KillScanProgress) -> Unit) {
        val known = result().reports.filter { !it.isUnreadable }.associateBy { it.packageName }
        val apps = packages.getInstalledPackages(PackageManager.GET_PERMISSIONS).filter(::mayKill).sortedBy { it.packageName }
        val reports = ArrayList<KillCodeReport>(apps.size)
        var isComplete = false
        try {
            for ((index, app) in apps.withIndex()) {
                currentCoroutineContext().ensureActive()
                onProgress(KillScanProgress(index, apps.size, app.packageName))
                val version = PackageInfoCompat.getLongVersionCode(app)
                reports += known[app.packageName]?.takeIf { it.versionCode == version } ?: read(app, version, shell)
            }
            isComplete = true
        } finally {
            // После отмены сохраняем то, что успели.
            val done = reports.mapTo(HashSet()) { it.packageName }
            val rest = if (isComplete) emptyList() else known.values.filter { it.packageName !in done }
            try {
                saved.update { SavedKillCode(key, reports + rest, isComplete) }
            } catch (_: IOException) {
                // Останется прежний результат.
            }
        }
    }

    private suspend fun read(app: PackageInfo, version: Long, shell: ShellExecutor?): KillCodeReport = try {
        KillCodeReport(app.packageName, version, code(app, shell))
    } catch (_: IOException) {
        KillCodeReport(app.packageName, version, isUnreadable = true)
    } catch (_: VirtualMachineError) {
        // Приложение не поместилось в память. Остальные от этого не зависят.
        KillCodeReport(app.packageName, version, isUnreadable = true)
    }

    private suspend fun code(app: PackageInfo, shell: ShellExecutor?): KillCode? {
        val info = app.applicationInfo!!
        val files = listOf(File(info.sourceDir)) + info.splitSourceDirs.orEmpty().map(::File)
        val coroutine = currentCoroutineContext()
        return try {
            scan(files) { !coroutine.isActive }
        } catch (e: IOException) {
            if (shell == null) throw e
            copies.use(files, shell) { copy -> scan(copy) { !coroutine.isActive } }
        }
    }

    /** @throws IOException если файл не читается или испорчен */
    private fun scan(files: List<File>, isCancelled: () -> Boolean): KillCode? = try {
        ApkArchive(files.first(), files.drop(1)).use { KillScan(it, MAX_LOADED_DEX, isCancelled = isCancelled).scan() }
    } catch (e: ApkFormatException) {
        throw IOException(e.message, e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        throw IOException(e.toString(), e)
    }

    /** Без этих разрешений Android не даст остановить чужое приложение, поэтому остальные можно не читать. */
    private fun mayKill(app: PackageInfo): Boolean {
        val info = app.applicationInfo ?: return false
        if (info.sourceDir == null || info.packageName == context.packageName) return false
        if (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return false
        return info.uid % UIDS_PER_USER == Process.SYSTEM_UID || app.requestedPermissions.orEmpty().any { it in KILL_PERMISSIONS }
    }

    private companion object {
        const val UIDS_PER_USER = 100_000
        val MAX_LOADED_DEX = (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(64L shl 20)
        val KILL_PERMISSIONS = setOf(
            "android.permission.FORCE_STOP_PACKAGES", "android.permission.KILL_BACKGROUND_PROCESSES",
            "android.permission.REMOVE_TASKS", "android.permission.SET_PROCESS_LIMIT",
        )
    }
}
