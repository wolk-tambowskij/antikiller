package ru.antikiller.app.report

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.analyzer.codes.CodeEntry
import ru.antikiller.analyzer.killers.KillerSignature
import ru.antikiller.analyzer.killers.KillerSwitch
import ru.antikiller.app.AppGraph
import ru.antikiller.app.BuildConfig
import ru.antikiller.app.R
import ru.antikiller.app.killers.KillerEntry
import ru.antikiller.app.killers.KillerStatus
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.PhoneApps
import ru.antikiller.app.lists.DumpSpec
import ru.antikiller.app.lists.PhoneList
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Собирает всё, что понадобится, чтобы научить AntiKiller незнакомой прошивке. Приложений владельца в
 * отчёте нет: вместо их имён стоит пометка. Ничего никуда не отправляет, это делает кнопка «Поделиться».
 */
class FirmwareReport(private val app: Context, private val graph: AppGraph, private val shell: () -> ShellExecutor?) {
    private val apps = PhoneApps(app)

    /** @param words контекст с языком, который выбран на экране */
    suspend fun build(words: Context): String = withContext(Dispatchers.IO) {
        graph.codes.load()
        graph.killers.load()
        val packages = app.packageManager.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS)
        val (system, own) = packages.partition { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
        val privacy = Privacy(own.map { it.packageName }.toSet() - app.packageName, words.getString(R.string.report_own_app))
        val shell = shell()
        val sections = buildList {
            add(phone(words))
            add(words.getString(R.string.report_codes) to codes(words))
            add(words.getString(R.string.report_killers) to killers(words, graph.killers.status.value))
            add(words.getString(R.string.report_kills) to graph.killers.initiators().map { (who, count) -> "$count  $who" })
            add(words.getString(R.string.report_lists) to graph.lists.lists.value.orEmpty().map { list(words, it) })
            add(words.getString(R.string.report_similar) to similar(system))
            add(words.getString(R.string.report_screens) to screens(system))
            mechanisms().forEach { (signature, switch) -> add(words.getString(R.string.report_code, signature.name.get("en")) to ServiceCode(app).outline(switch.service, signature.packageName)) }
            if (shell != null) commands().forEach { command -> add("$ $command" to answer(words, shell, command)) }
        }
        val text = sections.joinToString("\n\n") { (title, lines) ->
            (listOf("== $title") + lines.ifEmpty { listOf(words.getString(R.string.report_nothing)) }).joinToString("\n")
        }
        val title = words.getString(R.string.report_title)
        listOfNotNull(title, words.getString(R.string.report_no_connection).takeIf { shell == null }, privacy.clean(text)).joinToString("\n\n", postfix = "\n")
    }

    private fun phone(words: Context) = words.getString(R.string.report_phone) to listOf(
        words.getString(R.string.journal_export_app, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
        words.getString(R.string.journal_export_phone, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
        "brand ${Build.BRAND}, device ${Build.DEVICE}, product ${Build.PRODUCT}, board ${Build.BOARD}, hardware ${Build.HARDWARE}",
        words.getString(R.string.journal_export_build, Build.FINGERPRINT),
        "security patch ${Build.VERSION.SECURITY_PATCH}, display ${Build.DISPLAY}",
    )

    private fun codes(words: Context): List<String> {
        val scan = graph.codes.result.value ?: return listOf(words.getString(R.string.report_not_scanned))
        val problems = scan.reports.mapNotNull { report -> report.problem?.let { "?  ${report.packageName}  ${it.kind}  ${it.detail}".trimEnd() } }
        val known = graph.codeBook.entries(scan.reports).filter { it.found.versionCode != 0L }
        return listOfNotNull(words.getString(R.string.report_incomplete).takeIf { !scan.isComplete }) + known.map(::code) + problems
    }

    private fun code(entry: CodeEntry): String {
        val found = entry.found
        val target = found.targets.firstNotNullOfOrNull { it.className ?: it.action }
        return listOfNotNull(
            entry.dial?.text ?: found.code, found.packageName, "v${found.versionCode}", "${entry.risk}", "${found.state}",
            found.action, found.handler, target?.let { "-> $it" }, "?".takeIf { entry.known == null },
        ).joinToString("  ")
    }

    private fun killers(words: Context, status: KillerStatus?): List<String> {
        if (status == null) return emptyList()
        val limit = status.limit?.let { "limit: current ${it.current}, override ${it.override}" }
        val notes = listOfNotNull(words.getString(R.string.report_not_scanned).takeIf { !status.code.isComplete }, limit) +
            status.code.unreadable.map { "$it  code not read" }
        return notes + status.report.entries.map { killer(it, status) } + status.properties.map { (name, value) -> "$name=$value" }
    }

    private fun killer(entry: KillerEntry, status: KillerStatus): String {
        val check = status.checks[entry.packageName]
        return listOfNotNull(
            entry.packageName, version(entry.packageName), "${entry.state}", entry.basis.joinToString("+"),
            entry.kills?.let { "kills ${it.count}" }, "kills since boot ${entry.killsSinceBoot}",
            status.pids?.get(entry.packageName)?.let { if (it.isEmpty()) "no process" else "process" },
            check?.let { "verdict ${it.verdict}" }, check?.services?.takeIf { it.isNotEmpty() }?.joinToString(prefix = "services "),
            (check?.switch ?: status.mechanisms[entry.packageName])?.let { "switch $it" },
            entry.code?.let { "code ${it.calls.joinToString("+")} on ${it.triggers.joinToString("+")} in ${it.component}" },
        ).joinToString("  ")
    }

    /** Списки, которые составил владелец, показаны только числом. */
    private fun list(words: Context, list: PhoneList): String {
        val content = list.content ?: return "${list.id}: ${words.getString(R.string.report_nothing)}"
        val names = when {
            list.spec == null -> content.fixed
            list.isEditable && list.spec !is DumpSpec && !content.isBuiltIn -> emptySet()
            else -> content.packages
        }
        val state = listOfNotNull("built-in".takeIf { content.isBuiltIn }, "unreadable".takeIf { content.isUnreadable }).joinToString("") { " ($it)" }
        return "${list.id}$state: ${content.packages.size} + ${content.fixed.size}, processes ${content.processes.size}" +
            names.sorted().joinToString("") { "\n  $it" }
    }

    /** Системные приложения, которые по имени похожи на киллеров и чистильщиков. */
    private fun similar(system: List<ApplicationInfo>): List<String> = system.map { it.packageName }.filter { SIMILAR.containsMatchIn(it) }.sorted()
        .map { name -> listOfNotNull(name, version(name), "${apps.state(name)}".takeIf { it != PackageState.ENABLED.name }).joinToString("  ") }

    /** Экраны прошивки, где, судя по названию, разрешают автозапуск и работу в фоне. */
    private suspend fun screens(system: List<ApplicationInfo>): List<String> = system.flatMap { info ->
        coroutineContext.ensureActive()
        try {
            app.packageManager.getPackageInfo(info.packageName, PackageManager.GET_ACTIVITIES).activities.orEmpty()
                .filter { it.exported && SCREENS.containsMatchIn(it.name.substringAfterLast('.')) }
                .map { listOfNotNull("${it.packageName}/${it.name}", it.permission?.let { permission -> "permission $permission" }).joinToString("  ") }
        } catch (_: PackageManager.NameNotFoundException) {
            emptyList()
        } catch (_: RuntimeException) {
            // У некоторых приложений столько экранов, что ответ не помещается в один вызов.
            emptyList()
        }
    }.sorted().take(MAX_LINES)

    private fun version(packageName: String): String? = try {
        app.packageManager.getPackageInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES).let { "v${it.versionName?.removePrefix("v")}" }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * Всё это только чтение. Настройки отбираются ещё на телефоне: остальные бывают личными и не должны
     * попасть даже в журнал. Списки, которые правит сам AntiKiller, тоже исключены.
     */
    private fun commands(): List<String> {
        val edited = graph.lists.base.lists.mapNotNull { it.setting }.joinToString("") { " | grep -v '^${it.key}='" }
        val dumps = graph.lists.base.lists.filterIsInstance<DumpSpec>().map { it.read }
        val backup = graph.killers.base.killers.flatMap { it.switchOff?.backup.orEmpty() }
        return (dumps + backup).distinct() + mechanisms().flatMap { it.second.study } +
            listOf("global", "system", "secure").map { "settings list $it | grep -iE '^[^=]*($WORDS)'$edited" } +
            "getprop | grep -iE '^\\[[^]]*($WORDS)'" +
            "ls -d /system/etc/* /system_ext/etc/* /product/etc/* /vendor/etc/* /odm/etc/* 2>/dev/null | grep -iE '($WORDS)[^/]*\$'" +
            SERVICES
    }

    /** Механизмы этого телефона, которые живут отдельно от своих приложений. */
    private fun mechanisms(): List<Pair<KillerSignature, KillerSwitch>> =
        graph.killers.base.killers.filter { apps.state(it.packageName) != PackageState.MISSING }.mapNotNull { killer -> killer.switchOff?.let { killer to it } }

    private suspend fun answer(words: Context, shell: ShellExecutor, command: String): List<String> = try {
        val lines = shell.run(ShellCommand.read(command)).allOutput.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
        when {
            // Служб бывает больше трёхсот: одной строкой они не помещаются в MAX_LINE.
            command == SERVICES -> lines.mapNotNull { SERVICE.matchEntire(it)?.groupValues?.get(1) }.chunked(SERVICES_IN_LINE) { it.joinToString(" ") }
            lines.size > MAX_LINES -> lines.take(MAX_LINES) + words.getString(R.string.report_cut, lines.size)
            else -> lines
        }.map { it.take(MAX_LINE) }
    } catch (e: ShellException) {
        listOf(e.javaClass.simpleName + ": " + e.message.orEmpty())
    }

    companion object {
        /** Имя файла без пробелов и букв, которые не примет почта или мессенджер. */
        fun fileName(): String = "antikiller-${Build.MANUFACTURER}-${Build.MODEL}.txt".lowercase(Locale.ROOT).replace(Regex("[^a-z0-9.]+"), "-")

        private const val MAX_LINES = 200
        private const val MAX_LINE = 4_000
        private const val SERVICES = "service list"
        private const val SERVICES_IN_LINE = 20
        private val SERVICE = Regex("""\d+\s+([^:]+):.*""")
        private const val WORDS = "kill|white|clean|auto_?start|auto_?run|duraspeed|power_?sav|bg_|background|freez|protect"
        private val SIMILAR =
            Regex("kill|clean|duraspeed|power_?(sav|keep|center)|guard|boost|freez|optimi|autostart|phonem(aster|anager)|systemmanager|security(center|core)", RegexOption.IGNORE_CASE)
        private val SCREENS =
            Regex("auto_?(start|run|boot|launch)|start_?up|chain_?launch|white_?list|bg_?start|background_?(app|start|run|manage)|protect|power_?sav|battery_?opt|kill|clean", RegexOption.IGNORE_CASE)
    }
}
