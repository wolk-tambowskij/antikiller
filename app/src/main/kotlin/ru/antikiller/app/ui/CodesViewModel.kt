package ru.antikiller.app.ui

import android.app.Application
import android.content.res.Configuration
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.codes.CodeEntry
import ru.antikiller.analyzer.codes.CodeSource
import ru.antikiller.analyzer.codes.CodeState
import ru.antikiller.app.R
import ru.antikiller.app.codes.AndroidHandover
import ru.antikiller.app.codes.CodeHandover
import ru.antikiller.app.codes.HandoverResult
import ru.antikiller.app.codes.HandoverWay
import ru.antikiller.app.codes.RiskConsent
import ru.antikiller.app.codes.SavedScan
import ru.antikiller.app.graph

data class CodeRow(
    val entry: CodeEntry,
    val app: String,
    val name: String,
    val description: String,
    /** Почему код может не сработать. */
    val state: String?,
    /** Где код найден: класс или приложение. */
    val source: String?,
    /** Описания в словаре нет, оно построено по программе. */
    val isAutomatic: Boolean,
    /** Есть чем выполнить: доступен экран, который открывает код, или приложение «Телефон». */
    val canRun: Boolean = false,
) {
    val isOtherVariant get() = entry.found.state == CodeState.OTHER_VARIANT

    fun matches(query: String): Boolean {
        val texts = listOf(entry.found.code, entry.dial?.text.orEmpty(), name, description, app, entry.found.packageName)
        return texts.any { it.contains(query.trim(), ignoreCase = true) }
    }
}

data class ProblemRow(val packageName: String, val app: String, val text: String)

data class CodesContent(
    /** Первыми стандартные коды, дальше по приложениям. */
    val rows: List<CodeRow>,
    val problems: List<ProblemRow>,
    /** null: поиска ещё не было. */
    val scan: SavedScan?,
)

data class ShownRun(val id: String, val text: String)

/** Предупреждение, на которое владелец ещё не ответил. */
data class PendingHandover(val entry: CodeEntry, val way: HandoverWay, val warning: List<String>)

class CodesViewModel(private val app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    private val handover = CodeHandover(AndroidHandover(app, graph.codeRunner))
    private val configuration = MutableStateFlow<Configuration?>(null)

    /** Прочитан ли сохранённый результат: до этого «поиска ещё не было» говорить рано. */
    private val isLoaded = MutableStateFlow(false)

    val progress = graph.codes.progress
    val hasPhoneApp = graph.codeRunner.hasPhoneApp

    /** Последний выполненный код и что из этого вышло. */
    val lastRun: StateFlow<ShownRun?> = combine(graph.codeRunner.last, configuration.filterNotNull()) { run, configuration ->
        val texts = CodeTexts(app.createConfigurationContext(configuration))
        run?.let { texts.outcome(it.outcome) }?.let { ShownRun(run.id, it) }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), null)

    val isConnected: StateFlow<Boolean> = graph.connection.manager.state.map { it is ConnectionState.Connected }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), false)

    val content: StateFlow<CodesContent?> = combine(
        graph.codes.result, configuration.filterNotNull(), isLoaded.filter { it },
    ) { scan, configuration, _ ->
        build(scan, CodeTexts(app.createConfigurationContext(configuration)))
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), null)

    /** Поиск закончен, но список на экране ещё от прошлого: описания для сотен кодов собираются не мгновенно. */
    val isPreparing: StateFlow<Boolean> = combine(graph.codes.result, content) { scan, content -> content?.scan !== scan }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), false)

    private val mutablePending = MutableStateFlow<PendingHandover?>(null)
    val pending: StateFlow<PendingHandover?> = mutablePending

    private val mutableResult = MutableStateFlow<Pair<HandoverWay, HandoverResult>?>(null)
    val result: StateFlow<Pair<HandoverWay, HandoverResult>?> = mutableResult

    init {
        viewModelScope.launch {
            graph.codes.load()
            isLoaded.value = true
        }
    }

    fun scan() = graph.codes.start()
    fun cancelScan() = graph.codes.cancel()

    /** Язык приложения можно сменить на ходу, а модель экрана при этом остаётся прежней. */
    fun onConfiguration(value: Configuration) {
        configuration.value = value
    }

    fun send(entry: CodeEntry, way: HandoverWay) = finish(entry, way, handover.send(entry, way))

    /** Нажата кнопка подтверждения в предупреждающем окне. */
    fun confirm() {
        val pending = mutablePending.value ?: return
        mutablePending.value = null
        val consent = RiskConsent.givenByOwner(pending.entry, pending.way)
        finish(pending.entry, pending.way, handover.send(pending.entry, pending.way, consent))
    }

    fun dismiss() {
        mutablePending.value = null
    }

    fun resultShown() {
        mutableResult.value = null
    }

    private fun finish(entry: CodeEntry, way: HandoverWay, result: HandoverResult) {
        if (result == HandoverResult.CONSENT_NEEDED) {
            val texts = CodeTexts(configuration.value?.let(app::createConfigurationContext) ?: app)
            mutablePending.value = PendingHandover(entry, way, texts.warning(entry))
        } else {
            mutableResult.value = way to result
        }
    }

    private fun build(scan: SavedScan?, texts: CodeTexts): CodesContent {
        val names = HashMap<String, String>()
        fun appName(packageName: String) = names.getOrPut(packageName) { texts.appName(packageName) }
        val standard = app.createConfigurationContext(configuration.value!!).getString(R.string.codes_standard)
        val rows = graph.codeBook.entries(scan?.reports.orEmpty()).map { entry ->
            val isStandard = entry.found.source == CodeSource.STANDARD
            CodeRow(
                entry = entry,
                app = if (isStandard) standard else appName(entry.found.packageName),
                name = texts.name(entry),
                description = texts.description(entry),
                state = texts.state(entry),
                source = texts.source(entry),
                isAutomatic = entry.known == null,
                canRun = graph.codeRunner.canRun(entry),
            )
        }
        val order = compareBy<CodeRow>(
            { it.entry.found.source != CodeSource.STANDARD }, { it.app.lowercase() }, { it.entry.found.packageName },
            { it.entry.found.state }, { it.entry.found.code.length }, { it.entry.found.code },
        )
        val problems = scan?.reports.orEmpty().mapNotNull { report ->
            report.problem?.let { ProblemRow(report.packageName, appName(report.packageName), texts.problem(it)) }
        }
        return CodesContent(rows.sortedWith(order), problems.sortedBy { it.app.lowercase() }, scan)
    }

    private companion object {
        const val STOP_MS = 5_000L
    }
}

/** Выбранные уровни риска. Пустой набор означает «все». */
internal fun List<CodeRow>.visible(query: String, risks: Set<Risk>, withOtherVariants: Boolean): List<CodeRow> = filter { row ->
    (withOtherVariants || !row.isOtherVariant) && (risks.isEmpty() || row.entry.risk in risks) && row.matches(query)
}
