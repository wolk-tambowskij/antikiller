package ru.antikiller.app.codes

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.ApkFormatException
import ru.antikiller.analyzer.apk.AppManifest
import ru.antikiller.analyzer.apk.AppResources
import ru.antikiller.analyzer.apk.ArscResources
import ru.antikiller.analyzer.codes.AnalyzerLimits
import ru.antikiller.analyzer.codes.CodeSource
import ru.antikiller.analyzer.codes.FoundCode
import ru.antikiller.analyzer.codes.PackageAnalyzer
import ru.antikiller.analyzer.codes.PackageProblem
import ru.antikiller.analyzer.codes.PackageReport
import ru.antikiller.analyzer.codes.ProblemKind
import ru.antikiller.analyzer.codes.ReceiverTable
import ru.antikiller.app.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.time.Duration.Companion.minutes

data class ScanProgress(val done: Int, val total: Int, val packageName: String)

/**
 * Ищет секретные коды во всех системных приложениях. Ничего не меняет: читает файлы приложений,
 * а при готовом подключении ещё свойства телефона и файлы, которые приложению недоступны.
 */
class CodeScanner(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Готовое подключение или null. Само подключаться ради поиска приложение не должно. */
    private val shell: () -> ShellExecutor?,
) {
    private val packages: PackageManager = context.packageManager
    private val cache = ScanCache(
        File(context.filesDir, "codes.json"),
        key = "${Build.FINGERPRINT}|${BuildConfig.VERSION_NAME}|${BuildConfig.VERSION_CODE}",
    )
    private var job: Job? = null

    private val mutableProgress = MutableStateFlow<ScanProgress?>(null)

    /** null: поиск не идёт. */
    val progress: StateFlow<ScanProgress?> = mutableProgress

    private val mutableResult = MutableStateFlow<SavedScan?>(null)
    val result: StateFlow<SavedScan?> = mutableResult

    /** Показывает сохранённый результат, если он есть. Сам поиск начинает только владелец. */
    suspend fun load() = withContext(Dispatchers.IO) {
        if (mutableResult.value == null) mutableResult.compareAndSet(null, cache.load())
    }

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        mutableProgress.value = ScanProgress(0, 0, "")
        job = scope.launch(Dispatchers.IO) {
            try {
                scan()
            } finally {
                mutableProgress.value = null
            }
        }
    }

    @Synchronized
    fun cancel() {
        job?.cancel()
    }

    private suspend fun scan() {
        load()
        val shell = shell()
        val device = PhoneDevice.read(packages, shell)
        val apps = packages.getInstalledPackages(0).filter(::isActiveSystemApp).sortedBy { it.packageName }
        val saved = mutableResult.value?.reports.orEmpty().associateBy { it.packageName }
        val reports = ArrayList<PackageReport>(apps.size)
        var isComplete = false
        try {
            for ((index, app) in apps.withIndex()) {
                currentJob().ensureActive()
                mutableProgress.value = ScanProgress(index, apps.size, app.packageName)
                val version = PackageInfoCompat.getLongVersionCode(app)
                val known = saved[app.packageName]
                    ?.takeIf { it.versionCode == version && isFinal(it) && it.facts.all { fact -> fact.isSameOn(device) } }
                val job = currentJob()
                reports += known ?: analyze(app, version, device, shell) { !job.isActive }
            }
            currentJob().ensureActive()
            if (shell != null) addDeclared(reports, shell)
            isComplete = true
        } finally {
            // После отмены сохраняем то, что успели: в следующий раз эти приложения не разбираются заново.
            withContext(NonCancellable) {
                val done = reports.mapTo(HashSet()) { it.packageName }
                val rest = if (isComplete) emptyList() else saved.values.filter { it.packageName !in done }
                mutableResult.value = try {
                    cache.save(reports + rest, isComplete, shell != null)
                } catch (_: IOException) {
                    SavedScan("", reports + rest, isComplete, shell != null)
                }
            }
        }
    }

    private suspend fun currentJob() = kotlin.coroutines.coroutineContext.job

    private suspend fun analyze(
        app: PackageInfo,
        version: Long,
        device: PhoneDevice,
        shell: ShellExecutor?,
        isCancelled: () -> Boolean,
    ): PackageReport {
        val info = app.applicationInfo!!
        val files = listOf(File(info.sourceDir)) + info.splitSourceDirs.orEmpty().map(::File)
        val report = try {
            analyze(files, device, isCancelled) { PhoneResources(context, app.packageName) }
        } catch (e: IOException) {
            val problem = PackageProblem(ProblemKind.UNREADABLE, e.message.orEmpty())
            shell?.let { analyzeCopy(files, device, it, isCancelled) } ?: PackageReport(app.packageName, version, emptyList(), problem)
        }
        currentJob().ensureActive()
        return report
            // Версию сообщает система: по ней потом проверяется, не устарел ли разбор.
            .copy(packageName = app.packageName, versionCode = version)
    }

    /** @throws IOException если файл не читается или устроен так, что разобрать его нельзя */
    private fun analyze(
        files: List<File>,
        device: PhoneDevice,
        isCancelled: () -> Boolean,
        resources: (ApkArchive) -> AppResources,
    ): PackageReport = try {
        ApkArchive(files.first(), files.drop(1)).use { apk ->
            val manifest = AppManifest.read(apk)
            val scanLiterals = PackageAnalyzer.mayHoldLiterals(manifest)
            if (scanLiterals || manifest.receivers.any { it.filters.any(PackageAnalyzer::isSecretCode) }) {
                PackageAnalyzer(apk, resources(apk), device, scanLiterals, LIMITS, isCancelled).analyze(manifest)
            } else {
                PackageReport(manifest.packageName, manifest.versionCode, emptyList())
            }
        }
    } catch (e: ApkFormatException) {
        throw IOException(e.message, e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: RuntimeException) {
        // Одно испорченное приложение не должно останавливать поиск в остальных.
        throw IOException(e.toString(), e)
    }

    /** Файл не читается: забираем копию через подключение и разбираем её. */
    private suspend fun analyzeCopy(
        files: List<File>,
        device: PhoneDevice,
        shell: ShellExecutor,
        isCancelled: () -> Boolean,
    ): PackageReport? {
        val directory = File(context.cacheDir, "apk").apply { deleteRecursively(); mkdirs() }
        return try {
            val copies = files.mapIndexed { index, file -> File(directory, "$index.apk").also { copy(file, it, shell) } }
            analyze(copies, device, isCancelled) { ArscResources(it) }
        } catch (_: IOException) {
            null
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun copy(from: File, to: File, shell: ShellExecutor) = to.outputStream().buffered().use { output ->
        val command = ShellCommand.read("base64 ${shellQuote(from.path)}", COPY_TIMEOUT)
        val result = shell.stream(command) { line -> output.write(Base64.decode(line, Base64.DEFAULT)) }
        if (result.exitCode != 0) throw IOException("cannot read $from: ${result.stderr.take(200)}")
    }

    /** Приложения, которые разобрать не удалось: система всё равно знает коды из их манифестов. */
    private suspend fun addDeclared(reports: MutableList<PackageReport>, shell: ShellExecutor) {
        if (reports.none { it.problem?.kind == ProblemKind.UNREADABLE }) return
        val table = ReceiverTable()
        try {
            shell.stream(ShellCommand.read("dumpsys package -f r receiver", COPY_TIMEOUT), table::add)
        } catch (_: ShellException) {
            return
        }
        val receivers = table.secretCodeReceivers().groupBy { it.packageName }
        reports.replaceAll { report ->
            if (report.problem?.kind != ProblemKind.UNREADABLE) return@replaceAll report
            val codes = receivers[report.packageName].orEmpty().flatMap { receiver ->
                receiver.hosts.map { host ->
                    FoundCode(
                        report.packageName, report.versionCode, host, CodeSource.DECLARED,
                        action = receiver.actions.firstOrNull(), receiver = receiver.className,
                    )
                }
            }
            report.copy(codes = codes.distinctBy { it.code })
        }
    }

    /** Итог, который не изменится, если попробовать ещё раз. */
    private fun isFinal(report: PackageReport) =
        report.problem?.kind != ProblemKind.UNREADABLE && report.problem?.kind != ProblemKind.TOO_LARGE

    private fun isActiveSystemApp(app: PackageInfo): Boolean {
        val info = app.applicationInfo ?: return false
        return info.enabled && info.sourceDir != null &&
            info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }

    private companion object {
        val COPY_TIMEOUT = 5.minutes

        /** Разобранные классы занимают в несколько раз больше места, чем файл, поэтому доля памяти небольшая. */
        val LIMITS = AnalyzerLimits(
            timeoutMillis = 120_000,
            maxLoadedDexBytes = (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(64L shl 20),
        )
    }
}
