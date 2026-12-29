package ru.antikiller.app.ui

import android.app.Application
import android.content.ComponentName
import android.content.res.Configuration
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.antikiller.app.R
import ru.antikiller.app.graph
import ru.antikiller.app.killers.OwnScreens
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.lists.AppDirectory
import ru.antikiller.app.lists.AppGroup
import ru.antikiller.app.lists.AppList
import ru.antikiller.app.lists.DumpSpec
import ru.antikiller.app.lists.ListContent
import ru.antikiller.app.lists.ListOutcome
import ru.antikiller.app.lists.ListPage
import ru.antikiller.app.lists.NameTypeSpec
import ru.antikiller.app.lists.PhoneList
import ru.antikiller.app.lists.VendorScreen

/** Список на вкладке киллеров. */
data class ListCard(
    val id: String,
    val packageName: String?,
    val title: String,
    val summary: String,
    /** Сколько отметок сбросила прошивка. */
    val lost: Int,
)

/** Экран прошивки, где разрешают автозапуск. */
data class ScreenButton(val screen: VendorScreen, val app: String)

data class ListsContent(val cards: List<ListCard>, val screens: List<ScreenButton>)

/** Приложение, на экране которого меняют список. */
data class ListEditor(val app: String, val screen: ComponentName)

/** Открытый список. */
data class OpenList(
    val id: String,
    val title: String,
    val text: String,
    /** Что ещё важно знать о его нынешнем состоянии. */
    val notes: List<String>,
    val isEditable: Boolean,
    val canReset: Boolean,
    val group: AppGroup,
    /** `null`: телефон список не показал. */
    val page: ListPage?,
    /** Записи, которые нельзя выбрать на экране, но которые останутся на месте. */
    val processes: List<String>,
    val isComplete: Boolean,
    /** Не сохранённые изменения: пакет → название. */
    val added: Map<String, String>,
    val removed: Map<String, String>,
    /** Что сказать перед записью. */
    val warnings: List<String>,
    /** Отметки, которые сбросила прошивка: названия приложений. */
    val lost: List<String>,
    /** Экран, где этот список меняют; `null`: такого нет или сейчас он не откроется. */
    val editor: ListEditor?,
) {
    val isChanged get() = added.isNotEmpty() || removed.isNotEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
class ListsViewModel(private val app: Application) : AndroidViewModel(app) {
    private val center = app.graph.lists
    private val directory = AppDirectory(app)
    private val configuration = MutableStateFlow<Configuration?>(null)

    private data class Choice(val id: String? = null, val query: String = "", val group: AppGroup = AppGroup.OWN, val changes: Map<String, Boolean> = emptyMap())

    private val choice = MutableStateFlow(Choice())
    private val screens by lazy { center.screens() }

    val isSaving = center.isSaving
    val outcome = center.outcome
    val restored = center.restored

    val content: StateFlow<ListsContent> = combine(center.lists, configuration.filterNotNull()) { lists, configuration ->
        val context = app.createConfigurationContext(configuration)
        val texts = KillerTexts(context)
        ListsContent(
            cards = lists.orEmpty().map { list ->
                ListCard(
                    list.id, list.spec?.packageName, list.spec?.title?.let(texts::local) ?: context.getString(R.string.list_battery),
                    summary(list, context::getString), lost = if (list.isOff) 0 else list.lost.let { it.added.size + it.removed.size },
                )
            },
            screens = screens.map { ScreenButton(it, texts.appName(it.packageName)) },
        )
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), ListsContent(emptyList(), emptyList()))

    /** Названия читаются только ради открытого списка. */
    private val apps: StateFlow<AppList> = choice.map { it.id != null }.distinctUntilChanged()
        .flatMapLatest { isOpen -> if (isOpen) directory.load() else emptyFlow() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), AppList(emptyMap(), isComplete = false))

    /** `null`: ничего не открыто. */
    val open: StateFlow<OpenList?> = combine(center.lists, choice, apps, configuration.filterNotNull()) { lists, choice, apps, configuration ->
        lists?.find { it.id == choice.id }?.let { build(it, choice, apps, configuration) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), null)

    init {
        viewModelScope.launch {
            center.outcome.collect { outcome ->
                // Записанное больше не изменение. Если записалось не всё, остальное остаётся на экране.
                if (outcome is ListOutcome.Saved || outcome is ListOutcome.NoBackground || outcome is ListOutcome.NotRemoved) choice.value = choice.value.copy(changes = emptyMap())
            }
        }
    }

    fun onConfiguration(value: Configuration) {
        configuration.value = value
    }

    fun open(id: String) {
        choice.value = Choice(id)
    }

    fun refresh() {
        center.refresh()
    }

    fun close() {
        choice.value = Choice()
    }

    fun search(query: String) {
        choice.value = choice.value.copy(query = query)
    }

    fun show(group: AppGroup) {
        choice.value = choice.value.copy(group = group)
    }

    fun toggle(packageName: String) {
        val content = center.lists.value?.find { it.id == choice.value.id }?.content ?: return
        choice.value = choice.value.let { it.copy(changes = ListPage.toggled(content, it.changes, packageName)) }
    }

    fun forget() {
        choice.value = choice.value.copy(changes = emptyMap())
    }

    fun save(list: OpenList) {
        center.save(list.id, list.added.keys, list.removed.keys)
    }

    fun reset(list: OpenList) {
        center.reset(list.id)
    }

    fun bringBack(list: OpenList) {
        center.bringBack(list.id)
    }

    fun letGo(list: OpenList) = center.letGo(list.id)
    fun outcomeShown() = center.outcomeShown()

    fun appName(packageName: String): String = apps.value.items[packageName]?.name ?: KillerTexts(app).appName(packageName)

    fun listTitle(id: String): String = content.value.cards.find { it.id == id }?.title ?: id

    suspend fun icon(packageName: String, sizePx: Int): ImageBitmap? = directory.icon(packageName, sizePx)

    private fun summary(list: PhoneList, string: (Int, Int) -> String): String {
        if (list.isOff) return string(R.string.list_summary_off, 0)
        val content = list.content ?: return string(R.string.list_unread, 0)
        return when {
            content.isUnreadable -> string(R.string.list_summary_unreadable, 0)
            content.isBuiltIn -> string(R.string.list_summary_built_in, content.packages.size)
            list.isEditable -> string(R.string.list_summary, content.packages.size)
            else -> string(R.string.list_summary_view, content.packages.size)
        }
    }

    private fun build(list: PhoneList, choice: Choice, apps: AppList, configuration: Configuration): OpenList {
        val context = app.createConfigurationContext(configuration)
        val texts = KillerTexts(context)
        val spec = list.spec
        val content = list.content ?: ListContent(emptySet())
        // Часть отметок могла уже оказаться в списке.
        val changes = choice.changes.filter { (name, isChecked) -> isChecked != (name in content.packages) }
        fun names(wanted: Boolean) = changes.filterValues { it == wanted }.keys.associateWith { apps.items[it]?.name ?: it }
        val added = names(true)
        val removed = names(false)
        val isLast = (content.packages + added.keys - removed.keys).isEmpty()
        return OpenList(
            id = list.id,
            title = spec?.title?.let(texts::local) ?: context.getString(R.string.list_battery),
            text = spec?.text?.let(texts::local) ?: context.getString(R.string.list_battery_text),
            notes = buildList {
                if (list.isOff) add(context.getString(R.string.list_off, texts.appName(spec!!.packageName)))
                else if (list.content == null) add(context.getString(R.string.list_unread))
                if (spec == null) center.base.batteryNotes.filter { texts.isInstalled(it.packageName) }.forEach { add(texts.local(it.text)) }
                if (content.isUnreadable) add(context.getString(R.string.list_unreadable))
                else if (content.isBuiltIn) add(context.getString(R.string.list_built_in))
                if (list.isOwnerOff && spec != null && spec !is DumpSpec) add(context.getString(R.string.list_owner_off, texts.appName(spec.packageName)))
            },
            isEditable = list.isEditable,
            canReset = spec is NameTypeSpec && content.isStored,
            group = choice.group,
            page = list.content?.let { ListPage.build(it, apps, choice.group.takeIf { list.isEditable }, choice.query, changes) },
            processes = content.processes,
            isComplete = apps.isComplete,
            added = added,
            removed = removed,
            warnings = buildList {
                if (spec == null && added.isNotEmpty()) add(context.getString(R.string.list_save_background))
                if (spec is NameTypeSpec && isLast) add(context.getString(R.string.list_save_empty))
                else if (content.isBuiltIn) add(context.getString(R.string.list_save_replaces))
                if (content.broken.isNotEmpty()) add(context.getString(R.string.list_save_broken, content.broken.joinToString()))
            },
            lost = if (list.isOff) emptyList() else list.lost.let { it.added + it.removed }.map(texts::appName).sortedBy { it.lowercase() },
            editor = if (spec is DumpSpec && spec.isEditedInApp && !list.isOwnerOff) editor(spec.packageName, texts) else null,
        )
    }

    private fun editor(packageName: String, texts: KillerTexts): ListEditor? {
        val known = app.graph.killers.base.find(packageName)?.screens.orEmpty()
        return OwnScreens(app).find(packageName, PackageState.ENABLED, known)?.let { ListEditor(texts.appName(packageName), it) }
    }

    private companion object {
        const val STOP_MS = 5_000L
    }
}
