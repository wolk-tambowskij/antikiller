package ru.antikiller.app.lists

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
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
import kotlinx.serialization.Serializable
import ru.antikiller.adb.connect.currentUser
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.PhoneApps
import ru.antikiller.app.killers.SavedValue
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
) {
    val id get() = spec?.id ?: BATTERY
    val isEditable get() = content != null && (spec == null || spec is NameTypeSpec)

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

@Serializable
data class ListMemory(
    /** Разрешение работать в фоне, каким оно было до исключения: приложение → режим. */
    val background: Map<String, String> = emptyMap(),
)

/** Читает списки исключений и меняет их по просьбе владельца. */
class ListCenter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val shell: () -> ShellExecutor?,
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

    fun outcomeShown() {
        mutableOutcome.value = null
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
                        val content = orNull { read(shell, user, spec) }
                        val isHere = when (spec) {
                            // Настройка без самого механизма ничего не значит, если только её кто-то не задал.
                            is NameTypeSpec -> state != PackageState.MISSING || content?.isStored == true
                            is DumpSpec -> state != PackageState.MISSING || content != null
                            is XmlSpec -> content != null
                        }
                        if (isHere) PhoneList(spec, content, isOwnerOff = state != PackageState.ENABLED) else null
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

    fun save(id: String, added: Set<String>, removed: Set<String>) = change(id) { shell, user ->
        val before = mutableLists.value?.firstOrNull { it.id == id }?.content
        val content = editable(shell, user, id).change(added, removed)
        publish(id, content)
        val outcome = ListOutcome.of(id, before, content, added, removed)
        if (id == PhoneList.BATTERY && outcome is ListOutcome.Saved) {
            val refused = changeBackground(BackgroundWork(shell, user), added - content?.fixed.orEmpty(), removed)
            if (refused.isNotEmpty()) return@change ListOutcome.NoBackground(id, refused)
        }
        outcome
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
            if (before != null && before != BackgroundWork.ALLOW) memory.update { it.copy(background = mapOf(name to before) + it.background) }
            if (!work.set(name, BackgroundWork.ALLOW)) refused += name
        }
        for (name in removed) {
            val before = memory.value.background[name] ?: continue
            if (work.set(name, before)) memory.update { it.copy(background = it.background - name) }
        }
        return refused
    }

    private fun change(id: String, action: suspend (ShellExecutor, Int) -> ListOutcome) {
        mutableOutcome.value = null
        scope.launch(Dispatchers.IO) {
            turn.withLock {
                val shell = shell()
                mutableSaving.value = true
                mutableOutcome.value = try {
                    if (shell == null) ListOutcome.NoConnection(id) else action(shell, user(shell))
                } catch (_: ShellException) {
                    ListOutcome.NoConnection(id)
                } catch (_: IOException) {
                    ListOutcome.NoSpace(id)
                } finally {
                    mutableSaving.value = false
                }
            }
        }
    }

    /** Один список не ответил: это не повод молчать об остальных. Без связи продолжать нечем. */
    private suspend fun orNull(read: suspend () -> ListContent?): ListContent? = try {
        read()
    } catch (e: ShellException) {
        if (e is ShellException.ConnectFailed) throw e
        null
    }

    private suspend fun read(shell: ShellExecutor, user: Int, spec: VendorList): ListContent? = when (spec) {
        is NameTypeSpec -> NameTypeSetting(shell, user, spec)
        is DumpSpec -> DumpList(shell, spec)
        is XmlSpec -> XmlList(shell, spec)
    }.read()

    private fun editable(shell: ShellExecutor, user: Int, id: String): EditableList {
        if (id == PhoneList.BATTERY) return BatteryList(shell)
        return NameTypeSetting(shell, user, base.lists.filterIsInstance<NameTypeSpec>().first { it.id == id })
    }

    private fun publish(id: String, content: ListContent?) {
        mutableLists.value = mutableLists.value?.map { if (it.id == id) it.copy(content = content ?: it.content) else it }
    }

    private suspend fun user(shell: ShellExecutor) = shell.currentUser() ?: (Process.myUid() / UIDS_PER_USER)

    private companion object {
        const val UIDS_PER_USER = 100_000
    }
}
