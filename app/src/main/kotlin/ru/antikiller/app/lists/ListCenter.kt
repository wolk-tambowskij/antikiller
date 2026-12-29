package ru.antikiller.app.lists

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.antikiller.adb.connect.currentUser
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.ownProgram
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.PhoneApps
import ru.antikiller.app.killers.SavedValue
import ru.antikiller.app.shell.ServiceCall
import java.io.File
import java.io.IOException

/** Список исключений, который есть на этом телефоне. */
data class PhoneList(
    /** `null`: исключения батареи. */
    val spec: VendorList?,
    /** `null`: телефон его не показал. */
    val content: ListContent?,
    /** Приложение, которое по нему работает, отключено или удалено. */
    val isOwnerOff: Boolean = false,
    /** Сделанное здесь, чего в списке больше нет: прошивка составила его заново. */
    val lost: ListEdits = ListEdits(),
    /** Механизм выключен отдельно от своего приложения, как DuraSpeed. Что он сейчас хранит, неизвестно, поэтому и менять нечего. */
    val isOff: Boolean = false,
) {
    val id get() = spec?.id ?: BATTERY
    val isEditable get() = content != null && !isOff && (spec == null || spec.isEditable)

    companion object {
        const val BATTERY = "battery"
    }
}

/** Чем закончилась запись. */
sealed interface ListOutcome {
    val id: String

    /** Всё записано и прочитано обратно. */
    data class Saved(override val id: String, val isBuiltIn: Boolean) : ListOutcome

    /**
     * Записано не всё.
     * @param wrong приложения, с которыми не получилось
     */
    data class NotSaved(override val id: String, val wrong: Set<String>) : ListOutcome

    /** Служба умеет только добавлять: снять эти отметки не вышло, хотя остальное записано. */
    data class NotRemoved(override val id: String, val packages: Set<String>) : ListOutcome

    /** Исключение есть, но работать в фоне Android этим приложениям не разрешил. */
    data class NoBackground(override val id: String, val packages: Set<String>) : ListOutcome

    data class NoConnection(override val id: String) : ListOutcome

    /** Память телефона заполнена: прежние разрешения записать некуда, поэтому ничего не менялось. */
    data class NoSpace(override val id: String) : ListOutcome

    companion object {
        /** Судит о записи по тому, что прочитано после неё. */
        fun of(id: String, before: ListContent?, after: ListContent?, added: Set<String>, removed: Set<String>): ListOutcome {
            if (after == null) return NotSaved(id, added + removed)
            // Без приложений в списке действует вшитый, и отметки возвращаются сами: об этом предупреждало окно.
            val isEmptied = (before?.packages.orEmpty() + added - removed).isEmpty()
            if (isEmptied && after.isBuiltIn) return Saved(id, isBuiltIn = true)
            val wrong = (added - after.packages - after.fixed) + (removed intersect after.packages)
            return if (wrong.isEmpty()) Saved(id, after.isBuiltIn) else NotSaved(id, wrong)
        }
    }
}

/** Читает списки исключений и меняет их по просьбе владельца. */
class ListCenter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val shell: () -> ShellExecutor?,
    /** Выключен ли механизм этого приложения. */
    private val isOff: (String) -> Boolean,
) {
    val base: ListBase by lazy {
        ListBase.parse(context.assets.open("killers/lists.json").bufferedReader().use { it.readText() })
    }
    private val memory = SavedValue(File(context.filesDir, "killers/lists.json"), ListMemory.serializer(), ListMemory())
    private val turn = Mutex()
    private var reading: Deferred<Boolean>? = null

    private val mutableLists = MutableStateFlow<List<PhoneList>?>(null)

    /** `null`: телефон ещё не читали. */
    val lists: StateFlow<List<PhoneList>?> = mutableLists

    private val mutableSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = mutableSaving

    private val mutableOutcome = MutableStateFlow<ListOutcome?>(null)
    val outcome: StateFlow<ListOutcome?> = mutableOutcome

    private val mutableRestored = MutableStateFlow<List<ListOutcome>?>(null)

    /** Чем закончилось восстановление из файла, по каждому списку. */
    val restored: StateFlow<List<ListOutcome>?> = mutableRestored

    fun outcomeShown() {
        mutableOutcome.value = null
        mutableRestored.value = null
    }

    /** Экраны автозапуска и фоновой работы, которые на этом телефоне есть и открываются. */
    fun screens(): List<VendorScreen> = base.screens.filter { screen ->
        try {
            val info = context.packageManager.getActivityInfo(ComponentName(screen.packageName, screen.activity), 0)
            info.exported && (info.permission == null || context.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    /** Второй вызов во время чтения ждёт того же результата. @return получилось ли */
    @Synchronized
    fun refresh(): Deferred<Boolean> {
        reading?.takeIf { it.isActive }?.let { return it }
        return scope.async(Dispatchers.IO) {
            turn.withLock {
                val shell = shell() ?: return@withLock false
                try {
                    val user = user(shell)
                    val apps = PhoneApps(context)
                    val vendor = base.lists.mapNotNull { spec ->
                        val state = apps.state(spec.packageName)
                        val content = if (Build.VERSION.SDK_INT < spec.minSdk) null else orNull { adapter(shell, user, spec).read() }
                        val isHere = when (spec) {
                            // Настройка без самого механизма ничего не значит, если только её кто-то не задал.
                            is NameTypeSpec -> state != PackageState.MISSING || content?.isStored == true
                            is DumpSpec -> state != PackageState.MISSING || content != null
                            is AppOpSpec -> state != PackageState.MISSING && Build.VERSION.SDK_INT >= spec.minSdk
                            is NamesSpec, is XmlSpec -> content != null
                        }
                        if (isHere) PhoneList(spec, content, isOwnerOff = state != PackageState.ENABLED, lost(spec, content, apps), isOff(spec.packageName)) else null
                    }
                    mutableLists.value = listOf(PhoneList(null, orNull { BatteryList(shell).read() })) + vendor
                    true
                } catch (_: ShellException) {
                    // Подробности в журнале, на экране остаётся прежнее.
                    false
                }
            }
        }.also { reading = it }
    }

    fun save(id: String, added: Set<String>, removed: Set<String>) = change(id) { shell, user -> write(shell, user, id, added, removed) }

    /** Возвращает отметки, которые прошивка сбросила. */
    fun bringBack(id: String) = change(id) { shell, user ->
        val lost = mutableLists.value?.find { it.id == id }?.lost ?: ListEdits()
        write(shell, user, id, lost.added, lost.removed)
    }

    /** Сброшенные отметки больше не нужны. */
    fun letGo(id: String) {
        scope.launch(Dispatchers.IO) {
            turn.withLock {
                val list = mutableLists.value?.find { it.id == id } ?: return@withLock
                try {
                    memory.update { it.withEdits(id, it.edits(id) - list.lost) }
                    publish(id, list.content)
                } catch (_: IOException) {
                    mutableOutcome.value = ListOutcome.NoSpace(id)
                }
            }
        }
    }

    /** Меняет сразу несколько списков. То, что один не записался, остальным не мешает. */
    fun restore(changes: Map<String, ListEdits>) {
        scope.launch(Dispatchers.IO) {
            turn.withLock {
                mutableSaving.value = true
                try {
                    mutableRestored.value = changes.map { (id, edits) -> attempt(id) { shell, user -> write(shell, user, id, edits.added, edits.removed) } }
                } finally {
                    mutableSaving.value = false
                }
            }
        }
    }

    /** Есть ли отметки, которые прошивка может сбросить. */
    fun hasEdits(): Boolean = memory.value.edits.isNotEmpty()

    /** Списки, где сделанное здесь пропадает при каждой перезагрузке. Читать телефон для этого не нужно. */
    fun resetByReboot(): List<VendorList> {
        val edits = memory.value.edits
        return if (edits.isEmpty()) emptyList() else base.lists.filter { it is DumpSpec && it.id in edits && PhoneApps(context).state(it.packageName) != PackageState.MISSING }
    }

    private suspend fun write(shell: ShellExecutor, user: Int, id: String, added: Set<String>, removed: Set<String>): ListOutcome {
        val list = mutableLists.value?.firstOrNull { it.id == id }
        val spec = base.lists.find { it.id == id }
        val adapter = adapter(shell, user, spec) as EditableList
        // Сначала запись о том, что просил владелец, потом сами изменения: иначе после сбоя её не восстановить.
        if (spec?.isForgetful == true) memory.update { it.withEdits(id, it.edits(id).then(added, removed)) }
        val content = adapter.change(added, removed)
        val outcome = ListOutcome.of(id, list?.content, content, added, removed)
        if (spec?.isForgetful == true && content != null) {
            // Чего телефон не принял, того он и не сбросит.
            val refused = ListEdits(added - content.packages, removed intersect content.packages)
            memory.update { it.withEdits(id, it.edits(id) - refused) }
        }
        publish(id, content)
        if (spec is DumpSpec && content != null && outcome is ListOutcome.NotSaved && removed.containsAll(outcome.wrong)) return ListOutcome.NotRemoved(id, outcome.wrong)
        if (id == PhoneList.BATTERY && outcome is ListOutcome.Saved) {
            val refused = changeBackground(BackgroundWork(shell, user), added - content?.fixed.orEmpty(), removed)
            if (refused.isNotEmpty()) return ListOutcome.NoBackground(id, refused)
        }
        return outcome
    }

    /** Возвращает список, вшитый в механизм. */
    fun reset(id: String) = change(id) { shell, user ->
        val content = NameTypeSetting(shell, user, base.lists.filterIsInstance<NameTypeSpec>().first { it.id == id }).reset()
        publish(id, content)
        if (content.isStored) ListOutcome.NotSaved(id, content.packages) else ListOutcome.Saved(id, isBuiltIn = true)
    }

    /** @return кому работать в фоне разрешить не удалось */
    private suspend fun changeBackground(work: BackgroundWork, added: Set<String>, removed: Set<String>): Set<String> {
        val refused = LinkedHashSet<String>()
        for (name in added) {
            val before = work.mode(name)
            // Прежняя запись устарела, если исключение снимали в настройках Android.
            if (before != null && before != BackgroundWork.ALLOW) memory.update { it.copy(background = it.background + (name to before)) }
            if (!work.set(name, BackgroundWork.ALLOW)) refused += name
        }
        for (name in removed) {
            val before = memory.value.background[name] ?: continue
            if (work.set(name, before)) memory.update { it.copy(background = it.background - name) }
        }
        return refused
    }

    private fun change(id: String, action: suspend (ShellExecutor, Int) -> ListOutcome): Deferred<ListOutcome> {
        mutableOutcome.value = null
        return scope.async(Dispatchers.IO) {
            turn.withLock {
                mutableSaving.value = true
                try {
                    attempt(id, action).also { mutableOutcome.value = it }
                } finally {
                    mutableSaving.value = false
                }
            }
        }
    }

    private suspend fun attempt(id: String, action: suspend (ShellExecutor, Int) -> ListOutcome): ListOutcome = try {
        shell()?.let { action(it, user(it)) } ?: ListOutcome.NoConnection(id)
    } catch (_: ShellException) {
        ListOutcome.NoConnection(id)
    } catch (_: IOException) {
        ListOutcome.NoSpace(id)
    }

    /** Один список не ответил: это не повод молчать об остальных. Без связи продолжать нечем. */
    private suspend fun orNull(read: suspend () -> ListContent?): ListContent? = try {
        read()
    } catch (e: ShellException) {
        if (e is ShellException.ConnectFailed) throw e
        null
    }

    /** @param spec `null`: исключения батареи */
    private fun adapter(shell: ShellExecutor, user: Int, spec: VendorList?): ListAdapter = when (spec) {
        null -> BatteryList(shell)
        is NameTypeSpec -> NameTypeSetting(shell, user, spec)
        is NamesSpec -> NamesSetting(shell, user, spec)
        is AppOpSpec -> AppOpList(shell, user, spec, PhoneModes(context))
        is DumpSpec -> spec.write?.let { ServiceList(shell, spec, it, call(it, spec.packageName), memory.value.edits(spec.id).added) } ?: DumpList(shell, spec)
        is XmlSpec -> XmlList(shell, spec)
    }

    /** `null`: приложения службы на телефоне нет, взять код для вызова неоткуда. */
    private fun call(write: ServiceWrite, owner: String): String? = try {
        val apk = context.packageManager.getApplicationInfo(owner, PackageManager.MATCH_UNINSTALLED_PACKAGES).publicSourceDir
        apk?.let { ownProgram(context.applicationInfo.sourceDir, ServiceCall::class.java.name, write.service, write.type, write.method, it) }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun publish(id: String, content: ListContent?) {
        mutableLists.value = mutableLists.value?.map { list ->
            if (list.id == id) (content ?: list.content).let { list.copy(content = it, lost = lost(list.spec, it, PhoneApps(context))) } else list
        }
    }

    private fun lost(spec: VendorList?, content: ListContent?, apps: PhoneApps): ListEdits {
        // Выключенный механизм может список и не показать. Запомненное от этого не пропадает и должно попасть в файл.
        val known = content ?: ListContent(emptySet()).takeIf { spec != null && isOff(spec.packageName) }
        if (spec?.isForgetful != true || known == null) return ListEdits()
        return memory.value.edits(spec.id).lostIn(known) { apps.state(it) != PackageState.MISSING && apps.state(it) != PackageState.REMOVED }
    }

    private suspend fun user(shell: ShellExecutor) = shell.currentUser() ?: (Process.myUid() / UIDS_PER_USER)

    private companion object {
        const val UIDS_PER_USER = 100_000
    }
}
