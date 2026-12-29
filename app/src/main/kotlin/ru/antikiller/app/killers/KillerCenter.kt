package ru.antikiller.app.killers

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.antikiller.adb.connect.currentUser
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.KillReader
import ru.antikiller.adb.system.LimitReset
import ru.antikiller.adb.system.ProcessLimit
import ru.antikiller.adb.system.ProcessLimitControl
import ru.antikiller.adb.system.RunningProcess
import ru.antikiller.adb.system.getProperty
import ru.antikiller.adb.system.putProperty
import ru.antikiller.analyzer.killers.KillerBase
import ru.antikiller.analyzer.killers.KillerSignature
import ru.antikiller.app.shell.ProcessLimitReset
import java.io.File
import java.io.IOException

/** Всё, что известно о киллерах сейчас. */
data class KillerStatus(
    val report: KillerReport,
    /** Когда телефон читали через подключение; `null`: пока нет. */
    val readMillis: Long?,
    /** `null`, если не читали или прошивка его не показывает. */
    val limit: ProcessLimit?,
    /** Проверка отключённых приложений. */
    val checks: Map<String, PackageCheck>,
    /** Приложение → номера его процессов; `null`: ещё не читали. */
    val pids: Map<String, List<Int>>?,
    /** Механизмы, которые работают отдельно от своих приложений: приложение → что ответила служба. */
    val mechanisms: Map<String, SwitchState>,
    /** Из них те, что владелец выключил, а они снова работают. Само приложение включено. */
    val switchedBack: List<String>,
    /** Отключённые приложения, о которых телефон не ответил. */
    val unread: Set<String>,
    /** Свойства, которыми управляются киллеры: имя → значение. */
    val properties: Map<String, String?>,
    val code: SavedKillCode,
    /** Изменения вступят в силу только после перезагрузки. */
    val isRebootNeeded: Boolean,
    /** Телефон перезагружен, но подключения для проверки ещё не было. */
    val isCheckAwaited: Boolean,
    /** На телефоне есть рабочий профиль или другие пользователи: на них отключение не действует. */
    val hasProfiles: Boolean,
    /** Прошивка обновилась с прошлой проверки. */
    val isFirmwareNew: Boolean,
) {
    val cameBack get() = checks.values.filter { it.verdict == CheckVerdict.CAME_BACK }.map { it.packageName }
    val stillWorking get() =
        checks.values.filter { it.verdict == CheckVerdict.STILL_WORKS || it.verdict == CheckVerdict.SWITCH_IS_ON }.map { it.packageName }

    /** Отключено и никого не останавливает, но процесс запущен. */
    val idle get() = checks.values.filter { it.verdict == CheckVerdict.IDLE_PROCESS }.map { it.packageName }

    /** Отключённое есть, и после перезагрузки оно не вернулось и не запускалось. */
    val isAllOff get() = checks.isNotEmpty() && unread.isEmpty() && checks.values.all { it.verdict == CheckVerdict.OFF }
}

sealed interface KillerWork {
    data object Reading : KillerWork
    data class Scanning(val progress: KillScanProgress) : KillerWork
    data object Changing : KillerWork
}

/** Чем закончилось действие, которое попросил владелец. */
sealed interface KillerOutcome {
    data class Changed(val packageName: String, val state: PackageState, val isSwitchRestored: Boolean = true) : KillerOutcome
    data class NotChanged(val packageName: String, val answer: String) : KillerOutcome
    data class SwitchNeeded(val packageName: String, val way: DisableWay, val state: SwitchState, val wasDisabled: Boolean) : KillerOutcome

    /** Команда не подействовала, а приложение как было, так и осталось. */
    data class SwitchNotTurned(val packageName: String) : KillerOutcome
    data class ProcessStopped(val packageName: String) : KillerOutcome

    /** @param isRestarted процесс завершился, но система запустила новый */
    data class ProcessStays(val packageName: String, val isRestarted: Boolean, val answer: String) : KillerOutcome
    data class Forbidden(val packageName: String) : KillerOutcome
    data class LimitGone(val limit: ProcessLimit) : KillerOutcome
    data class LimitStays(val limit: ProcessLimit?, val answer: String) : KillerOutcome
    data class PropertyNotChanged(val name: String) : KillerOutcome

    /** Связи нет, или она оборвалась раньше, чем стало ясно, что получилось. */
    data object NoConnection : KillerOutcome

    /** Телефон не перезагружается командой. */
    data class NotRebooted(val answer: String) : KillerOutcome

    /** Память телефона заполнена: без записи о прежнем состоянии менять ничего нельзя. */
    data object NoSpace : KillerOutcome
}

/**
 * Собирает сведения о киллерах и выполняет то, что просит владелец. Само приложение только читает:
 * меняют что-либо лишь функции, которые вызывает кнопка.
 */
class KillerCenter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val shell: () -> ShellExecutor?,
) {
    /** Не читается с диска, пока не понадобится: приложение запускается и ради уведомлений. */
    val base: KillerBase by lazy {
        KillerBase.parse(context.assets.open("killers/base.json").bufferedReader().use { it.readText() })
    }
    private val scanner = KillCodeScanner(context)
    private val memory = SavedValue(File(context.filesDir, "killers/state.json"), KillerMemory.serializer(), KillerMemory())
    private val history = SavedValue(File(context.filesDir, "killers/history.json"), KillHistory.serializer(), KillHistory())
    private val protection by lazy { Protection(base) { PhoneApps(context).inUse() } }

    /** Чтение и изменения идут по одному. */
    private val turn = Mutex()

    @Volatile
    private var isFirmwareNew = false
    private var reading: Deferred<Boolean>? = null
    private var scanning: Deferred<Unit>? = null

    private val mutableStatus = MutableStateFlow<KillerStatus?>(null)

    /** `null`: ещё не прочитано даже то, что видно без подключения. */
    val status: StateFlow<KillerStatus?> = mutableStatus

    private val mutableWork = MutableStateFlow<KillerWork?>(null)
    val work: StateFlow<KillerWork?> = mutableWork

    private val mutableOutcome = MutableStateFlow<KillerOutcome?>(null)
    val outcome: StateFlow<KillerOutcome?> = mutableOutcome

    /** Владелец увидел итог. */
    fun outcomeShown() {
        mutableOutcome.value = null
    }

    /** Показывает то, что известно без подключения. */
    suspend fun load() = withContext(Dispatchers.IO) {
        if (mutableStatus.value == null) turn.withLock { if (mutableStatus.value == null) publish(describe()) }
    }

    /** Читает телефон. Второй вызов во время чтения ждёт того же результата. @return получилось ли */
    @Synchronized
    fun refresh(): Deferred<Boolean> {
        reading?.takeIf { it.isActive }?.let { return it }
        return scope.async(Dispatchers.IO) {
            turn.withLock {
                val shell = shell()
                try {
                    if (shell != null) working(KillerWork.Reading) { read(shell) } else publish(describe())
                    shell != null
                } catch (_: ShellException) {
                    // Подробности в журнале, на экране остаётся прежнее.
                    if (mutableStatus.value == null) publish(describe())
                    false
                }
            }
        }.also { reading = it }
    }

    /** При каждом возвращении в приложение: прошивка могла вернуть отключённое. */
    fun refreshIfOld() {
        val last = mutableStatus.value?.readMillis ?: 0
        if (shell() != null && System.currentTimeMillis() - last > FRESH_MILLIS) refresh()
    }

    /** Полный поиск: код системных приложений и всё, что читает [refresh]. */
    @Synchronized
    fun scan() {
        if (scanning?.isActive == true) return
        scanning = scope.async(Dispatchers.IO) {
            turn.withLock {
                working(KillerWork.Scanning(KillScanProgress(0, 0, ""))) {
                    scanner.scan(shell()) { mutableWork.value = KillerWork.Scanning(it) }
                }
                // Найденное показываем сразу: телефон после долгого поиска может и не ответить.
                publish(describe())
            }
            refresh().await()
        }
    }

    @Synchronized
    fun cancelScan() {
        scanning?.cancel()
    }

    fun disable(packageName: String, way: DisableWay, consent: DisableConsent, isSwitchedOffByOwner: Boolean = false) = change { shell, user ->
        // Запрет стоит и глубже, но тогда сначала сохранялось бы состояние, которое никто не изменит.
        if (protection.isProtected(packageName)) return@change KillerOutcome.Forbidden(packageName)
        val signature = base.find(packageName)
        val steps = steps(shell, user)
        remember(packageName, signature, steps)
        when (val result = steps.disable(packageName, signature, way, consent, isSwitchedOffByOwner)) {
            is DisableResult.SwitchNeeded -> KillerOutcome.SwitchNeeded(packageName, way, result.state, result.wasDisabled)
            is DisableResult.Changed -> outcomeOf(packageName, result.change).also { outcome ->
                if (outcome is KillerOutcome.Changed) memory.update { it.disabled(packageName, bootCount()) }
            }
        }
    }

    private suspend fun remember(packageName: String, signature: KillerSignature?, steps: DisableSteps) {
        if (packageName in memory.value.originals) return
        val original = steps.original(packageName, signature, System.currentTimeMillis())
        memory.update { it.remember(packageName, original) }
    }

    /** Владелец отказался выключать переключатель сам: приложение возвращается в то состояние, в каком было. */
    fun leaveDisabled(packageName: String, way: DisableWay) = change { shell, user ->
        val change = PackageControl(shell, user, protection).disable(packageName, way, DisableConsent.givenByOwner(packageName, way))
        outcomeOf(packageName, change).takeIf { it !is KillerOutcome.Changed }
    }

    /** Включает или выключает механизм, который работает отдельно от приложения. Само приложение не меняется. */
    fun setSwitch(packageName: String, isOn: Boolean) = change { shell, user ->
        val signature = base.find(packageName)
        val switch = requireNotNull(signature?.switchOff) { "no mechanism" }
        val steps = steps(shell, user)
        if (!isOn) remember(packageName, signature, steps)
        val outcome = steps.setSwitch(packageName, switch, isOn, memory.value.originals[packageName]?.switch)
        if (outcome == null) {
            memory.update { it.switched(packageName, isOn) }
            mutableStatus.value?.let { publish(it.copy(mechanisms = it.mechanisms + (packageName to if (isOn) SwitchState.ON else SwitchState.OFF))) }
        }
        outcome
    }

    /** Завершает процесс, который Android держит запущенным и после отключения приложения. */
    fun stopProcess(packageName: String) = change { shell, user ->
        val apps = PhoneApps(context)
        ProcessStop(shell, user, protection) { name -> apps.pidsOf(name, RunningProcess.read(shell, System.currentTimeMillis())) }.stop(packageName)
    }

    fun enable(packageName: String) = change { shell, user ->
        val result = steps(shell, user).enable(packageName, base.find(packageName), memory.value.originals[packageName])
        when (val outcome = outcomeOf(packageName, result.change)) {
            is KillerOutcome.Changed -> {
                memory.update { it.enabled(packageName, bootCount()) }
                outcome.copy(isSwitchRestored = result.isSwitchRestored)
            }
            else -> outcome
        }
    }

    /** Отключённое снова включено, и владельца это устраивает: больше об этом не напоминаем. */
    fun keepEnabled(packageName: String) {
        scope.launch(Dispatchers.IO) {
            turn.withLock {
                try {
                    memory.update { it.forgotten(packageName) }
                } catch (_: IOException) {
                    return@withLock mutableOutcome.emit(KillerOutcome.NoSpace)
                }
                publish(describe().let { it.copy(checks = it.checks - packageName, switchedBack = it.switchedBack - packageName) })
            }
        }
    }

    fun resetLimit() = change { shell, _ ->
        when (val result = ProcessLimitControl(shell).reset(context.applicationInfo.sourceDir, ProcessLimitReset::class.java.name)) {
            is LimitReset.Done -> KillerOutcome.LimitGone(result.limit).also { memory.update { it.copy(wasLimitReset = true) } }
            is LimitReset.StillThere -> KillerOutcome.LimitStays(result.limit, result.answer)
        }
    }

    /** Только через root: shell эти свойства менять запрещено. */
    fun setProperty(name: String, value: String) = change { shell, _ ->
        require(base.killers.any { signature -> signature.properties.any { it.name == name } }) { "unknown property" }
        if (shell.putProperty(name, value)) null else KillerOutcome.PropertyNotChanged(name)
    }

    fun reboot() {
        scope.launch(Dispatchers.IO) {
            val shell = shell()
            mutableOutcome.value = if (shell == null) KillerOutcome.NoConnection else rebootPhone(shell)
        }
    }

    /** Кто и сколько раз останавливал приложения, дословно из журнала завершений. Кого именно, здесь не сказано. */
    fun initiators(): List<Pair<String, Int>> = history.value.kills.groupingBy { "${it.kind}  ${it.by ?: "?"}" }.eachCount().toList().sortedByDescending { it.second }

    /** Есть ли что проверять после загрузки телефона. */
    fun hasSomethingToCheck(): Boolean = memory.value.let { it.disabled.isNotEmpty() || it.switchedOff.isNotEmpty() || it.wasLimitReset }

    /** Владелец выключил механизм этого приложения или отключил его целиком. */
    fun isSwitchedOff(packageName: String): Boolean = memory.value.let { packageName in it.switchedOff || packageName in it.disabled }

    /** Сделанное до перезагрузки ждёт проверки. */
    fun isCheckAwaited(): Boolean = memory.value.awaitingReboot.values.any { it != bootCount() }

    /** Лимит снимали через AntiKiller, а он снова появился. */
    fun isLimitBack(status: KillerStatus): Boolean = memory.value.wasLimitReset && status.limit?.isHidden == true

    private fun change(action: suspend (ShellExecutor, Int) -> KillerOutcome?) {
        mutableOutcome.value = null
        scope.launch(Dispatchers.IO) {
            turn.withLock {
                val shell = shell()
                if (shell == null) {
                    mutableOutcome.value = KillerOutcome.NoConnection
                    return@withLock
                }
                val outcome = working(KillerWork.Changing) {
                    try {
                        action(shell, shell.currentUser() ?: myUser)
                    } catch (_: ShellException) {
                        KillerOutcome.NoConnection
                    } catch (_: IOException) {
                        KillerOutcome.NoSpace
                    }
                }
                // Состояние после действия уже проверено, поэтому итог не ждёт, пока перечитается весь телефон.
                publish(describe().after(outcome))
                mutableOutcome.value = outcome
                if (outcome is KillerOutcome.Forbidden) return@withLock
                try {
                    working(KillerWork.Reading) { read(shell) }
                } catch (_: ShellException) {
                    // Остальное прочитается при следующем подключении.
                }
            }
        }
    }

    /** Прочитанное до действия больше не относится к тому, что изменилось. */
    private fun KillerStatus.after(outcome: KillerOutcome?) = when (outcome) {
        is KillerOutcome.Changed -> copy(checks = checks - outcome.packageName, unread = unread - outcome.packageName)
        is KillerOutcome.LimitGone -> copy(limit = outcome.limit)
        is KillerOutcome.ProcessStopped -> copy(
            pids = pids?.plus(outcome.packageName to emptyList()),
            checks = checks.mapValues { (name, check) -> if (name == outcome.packageName) check.copy(pids = emptyList(), services = emptyList()) else check },
        )
        else -> this
    }

    private fun outcomeOf(packageName: String, change: PackageChange): KillerOutcome = when (change) {
        is PackageChange.Done -> KillerOutcome.Changed(packageName, change.state)
        is PackageChange.Failed -> KillerOutcome.NotChanged(packageName, change.answer)
        PackageChange.Protected, PackageChange.ConsentNeeded -> KillerOutcome.Forbidden(packageName)
    }

    private suspend fun <T> working(work: KillerWork, action: suspend () -> T): T {
        mutableWork.value = work
        return try {
            action()
        } finally {
            mutableWork.value = null
        }
    }

    private suspend fun read(shell: ShellExecutor) {
        val now = System.currentTimeMillis()
        val snapshot = KillReader(shell, bootMillis(now)).read()
        try {
            history.update { it.plus(snapshot.kills, snapshot.screenOffs, now) }
        } catch (_: IOException) {
            // Журнал накопить не удалось, но всё остальное прочитать можно.
        }
        val limit = ProcessLimitControl(shell).read()
        val user = shell.currentUser() ?: myUser
        val seen = describe()
        val properties = seen.report.entries.flatMap { it.signature?.properties.orEmpty() }
            .associate { it.name to (shell.getProperty(it.name) ?: it.default) }
        val switches = SwitchControl(shell, user)
        val checker = Checker(shell, PackageControl(shell, user, protection), switches)
        val saved = memory.value
        val running = RunningProcess.read(shell, now)
        val apps = PhoneApps(context)
        val pids = seen.report.entries.associate { it.packageName to apps.pidsOf(it.packageName, running) }
        val checks = LinkedHashMap<String, PackageCheck>()
        val unread = LinkedHashSet<String>()
        val mechanisms = LinkedHashMap<String, SwitchState>()
        for (entry in seen.report.entries) {
            val name = entry.packageName
            val isWatched = entry.state != PackageState.ENABLED || name in saved.disabled
            try {
                val mechanism = entry.signature?.switchOff?.let { switches.state(it) }?.also { mechanisms[name] = it }
                if (isWatched) checks[name] = checker.check(entry, pids[name].orEmpty(), mechanism, saved.awaitingReboot[name] == bootCount())
            } catch (e: ShellException) {
                // Одно приложение не ответило: это не повод молчать об остальных. Без связи продолжать нечем.
                if (e is ShellException.ConnectFailed) throw e
                if (isWatched) unread += name
            }
        }
        val switchedBack = saved.switchedOff.filter { mechanisms[it] == SwitchState.ON && it !in checks }
        if (saved.fingerprint != null && saved.fingerprint != Build.FINGERPRINT) isFirmwareNew = true
        publish(
            seen.copy(
                readMillis = now, limit = limit, checks = checks, pids = pids, mechanisms = mechanisms, switchedBack = switchedBack,
                unread = unread, properties = properties,
                isCheckAwaited = false, isFirmwareNew = isFirmwareNew,
            ),
        )
        try {
            memory.update { it.checked(bootCount(), Build.FINGERPRINT) }
        } catch (_: IOException) {
            // Проверка повторится в следующий раз.
        }
    }

    /** То, что видно без подключения, вместе с прочитанным раньше. */
    private fun describe(): KillerStatus {
        val apps = PhoneApps(context)
        val code = scanner.result()
        val found = code.reports.mapNotNull { report -> report.code?.let { report.packageName to it } }.toMap()
        val inUse = apps.inUse()
        val isProtected = { name: String -> base.isProtected(name) || name in inUse }
        val boot = bootMillis(System.currentTimeMillis())
        val report = KillerCatalog.build(base, apps, isProtected, found, history.value, boot, memory.value.disabled)
        val before = mutableStatus.value
        return KillerStatus(
            report = report,
            readMillis = before?.readMillis,
            limit = before?.limit,
            checks = before?.checks.orEmpty(),
            pids = before?.pids,
            mechanisms = before?.mechanisms.orEmpty(),
            switchedBack = before?.switchedBack.orEmpty(),
            unread = before?.unread.orEmpty(),
            properties = before?.properties.orEmpty(),
            code = code,
            isRebootNeeded = memory.value.awaitingReboot.values.any { it == bootCount() },
            isCheckAwaited = isCheckAwaited(),
            hasProfiles = context.getSystemService(UserManager::class.java).userProfiles.size > 1,
            isFirmwareNew = isFirmwareNew,
        )
    }

    private fun publish(status: KillerStatus) {
        mutableStatus.value = status
    }

    private fun steps(shell: ShellExecutor, user: Int) = DisableSteps(PackageControl(shell, user, protection), SwitchControl(shell, user))

    private val myUser get() = Process.myUid() / UIDS_PER_USER

    private fun bootMillis(now: Long) = now - SystemClock.elapsedRealtime()

    private fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private companion object {
        const val UIDS_PER_USER = 100_000
        const val FRESH_MILLIS = 60_000L
    }
}
