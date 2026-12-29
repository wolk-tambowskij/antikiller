package ru.antikiller.app.ui

import android.app.Application
import android.content.ComponentName
import android.content.res.Configuration
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.analyzer.killers.DisableLevel
import ru.antikiller.app.R
import ru.antikiller.app.graph
import ru.antikiller.app.killers.CheckVerdict
import ru.antikiller.app.killers.DisableConsent
import ru.antikiller.app.killers.DisableWay
import ru.antikiller.app.killers.KillerEntry
import ru.antikiller.app.killers.KillerStatus
import ru.antikiller.app.killers.OwnScreens
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.SwitchState

/** Настройка прошивки, которая управляет киллером. */
data class PropertyRow(val name: String, val title: String, val isOn: Boolean)

data class KillerRow(
    val entry: KillerEntry,
    val name: String,
    val does: String,
    val basis: String,
    /** Что видно в коде; отдельно, если в описании этого нет. */
    val code: String?,
    val kills: String?,
    val loss: String,
    val phones: String?,
    val verdict: CheckVerdict?,
    /** Запущен ли процесс; `null`: телефон ещё не читали. */
    val isRunning: Boolean?,
    /** Телефон не ответил, что с отключённым приложением. */
    val isUnread: Boolean,
    /** Процесс, служба и остановки: по отдельности, это разные факты. */
    val facts: List<String>,
    val properties: List<PropertyRow>,
    /** Работает ли механизм, который живёт отдельно от приложения; `null`: такого нет или телефон не ответил. */
    val isSwitchOn: Boolean?,
    /** Механизм выключили здесь, а он снова работает. */
    val isSwitchedBack: Boolean,
    /** Его собственный экран настроек; `null`: такого нет. */
    val settings: ComponentName?,
) {
    val packageName get() = entry.packageName
    /** У отключённого остаётся кнопка для механизма, если переключить его прямо здесь нельзя. */
    val canDisable get() = !entry.isProtected && (entry.state == PackageState.ENABLED || verdict == CheckVerdict.SWITCH_UNKNOWN)
    val canEnable get() = entry.state == PackageState.DISABLED || entry.state == PackageState.REMOVED

    /** Процесс включённого приложения сразу запустится снова, поэтому кнопка есть только у отключённого. */
    val canStop get() = !entry.isProtected && canEnable
    val canOpenSettings get() = settings != null && entry.state == PackageState.ENABLED

    /** Следующая ступень после отключения. Решает владелец, а запущен ли процесс, написано рядом. */
    val canRemove get() = !entry.isProtected && entry.state == PackageState.DISABLED
}

data class KillersContent(
    val status: KillerStatus,
    val known: List<KillerRow>,
    val suspicions: List<KillerRow>,
    val untouchable: List<KillerRow>,
    /** Остановки, за которыми не стоит отдельное приложение. */
    val otherKills: List<String>,
    val isLimitBack: Boolean,
    /** Что из отключённого вернулось или продолжает работать. */
    val problem: String?,
    /** Что отключено, но запускается. */
    val idle: String?,
) {
    fun find(packageName: String): KillerRow? = (known + suspicions + untouchable).firstOrNull { it.packageName == packageName }
}

/** Отключение, на которое владелец ещё не согласился. */
data class PendingDisable(val row: KillerRow, val way: DisableWay)

class KillersViewModel(private val app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    private val killers = graph.killers
    private val configuration = MutableStateFlow<Configuration?>(null)

    val work = killers.work
    val outcome = killers.outcome

    val connection: StateFlow<ConnectionState.Connected?> = graph.connection.manager.state.map { it as? ConnectionState.Connected }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val content: StateFlow<KillersContent?> = combine(killers.status.filterNotNull(), configuration.filterNotNull()) { status, configuration ->
        build(status, KillerTexts(app.createConfigurationContext(configuration)), app.createConfigurationContext(configuration)::getString)
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), null)

    private val mutablePending = MutableStateFlow<PendingDisable?>(null)
    val pending: StateFlow<PendingDisable?> = mutablePending

    init {
        viewModelScope.launch { killers.load() }
    }

    /** Язык приложения можно сменить на ходу, а модель экрана при этом остаётся прежней. */
    fun onConfiguration(value: Configuration) {
        configuration.value = value
    }

    fun scan() = killers.scan()
    fun cancelScan() = killers.cancelScan()
    fun reboot() = killers.reboot()
    fun resetLimit() = killers.resetLimit()
    fun enable(packageName: String) = killers.enable(packageName)
    fun keepEnabled(packageName: String) = killers.keepEnabled(packageName)
    fun setProperty(name: String, isOn: Boolean) = killers.setProperty(name, if (isOn) "1" else "0")
    fun outcomeShown() = killers.outcomeShown()
    fun leaveDisabled(packageName: String, way: DisableWay) = killers.leaveDisabled(packageName, way)
    fun setSwitch(packageName: String, isOn: Boolean) = killers.setSwitch(packageName, isOn)
    fun stopProcess(packageName: String) = killers.stopProcess(packageName)

    /** Сначала окно с тем, что пропадёт. */
    fun askToDisable(row: KillerRow, way: DisableWay) {
        mutablePending.value = PendingDisable(row, way)
    }

    fun dismiss() {
        mutablePending.value = null
    }

    /** Нажата кнопка подтверждения в этом окне. */
    fun confirm() {
        val pending = mutablePending.value ?: return
        mutablePending.value = null
        val name = pending.row.packageName
        killers.disable(name, pending.way, DisableConsent.givenByOwner(name, pending.way))
    }

    /** Владелец выключил переключатель на экране самого механизма и просит продолжить. */
    fun switchedOff(packageName: String, way: DisableWay) {
        killers.disable(packageName, way, DisableConsent.givenByOwner(packageName, way), isSwitchedOffByOwner = true)
    }

    private fun build(status: KillerStatus, texts: KillerTexts, string: (Int, Int) -> String): KillersContent {
        val screens = OwnScreens(app)
        val rows = status.report.entries.map { row(it, status, texts, screens) }
        val (untouchable, others) = rows.partition { it.entry.isProtected }
        val report = status.report
        val names = rows.associate { it.packageName to it.name }
        return KillersContent(
            status = status,
            known = others.filter { !it.entry.isSuspicion },
            suspicions = others.filter { it.entry.isSuspicion },
            untouchable = untouchable,
            otherKills = listOfNotNull(
                report.byLimit?.let { string(R.string.kills_by_limit, it.count) },
                report.bySystem?.let { string(R.string.kills_by_system, it.count) },
                report.byUnknown?.let { string(R.string.kills_by_unknown, it.count) },
            ),
            isLimitBack = killers.isLimitBack(status),
            problem = texts.problem(status, names),
            idle = texts.idle(status, names),
        )
    }

    private fun row(entry: KillerEntry, status: KillerStatus, texts: KillerTexts, screens: OwnScreens): KillerRow {
        val check = status.checks[entry.packageName]
        val mechanism = status.mechanisms[entry.packageName]?.takeIf { it != SwitchState.UNKNOWN }
        return KillerRow(
            entry = entry,
            name = texts.name(entry),
            does = texts.does(entry),
            basis = texts.basis(entry),
            code = entry.code?.takeIf { entry.signature != null }?.let(texts::inCode),
            kills = entry.kills?.let(texts::kills),
            loss = texts.loss(entry),
            phones = entry.signature?.phones?.let(texts::local),
            verdict = check?.verdict,
            isRunning = status.pids?.let { !it[entry.packageName].isNullOrEmpty() },
            isUnread = entry.packageName in status.unread,
            facts = check?.takeIf { it.isOff }?.let { texts.check(it, isSwitchShown = mechanism != null) } ?: listOfNotNull(status.pids?.let { texts.process(it[entry.packageName].orEmpty()) }),
            properties = entry.signature?.properties.orEmpty().mapNotNull { property ->
                status.properties[property.name]?.let { PropertyRow(property.name, texts.local(property.title), isOn = it != "0") }
            },
            isSwitchOn = mechanism?.let { it == SwitchState.ON },
            isSwitchedBack = entry.packageName in status.switchedBack,
            settings = screens.find(entry.packageName, entry.state, entry.signature?.screens.orEmpty()),
        )
    }

    private companion object {
        const val STOP_MS = 5_000L
    }
}

/** Отключать можно, но с отдельной отметкой «понимаю последствия». */
internal val KillerRow.needsWarning get() = entry.level != DisableLevel.RECOMMENDED
