package ru.antikiller.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.antikiller.app.R
import ru.antikiller.app.connection.SettingsScreens
import ru.antikiller.app.lists.AppGroup
import ru.antikiller.app.lists.ListOutcome
import ru.antikiller.app.lists.ListRow
import ru.antikiller.app.lists.VendorScreen
import androidx.compose.material3.Tab as MaterialTab

/** Списки исключений этого телефона: раздел на вкладке киллеров. */
@Composable
internal fun ListsSection(content: ListsContent, connected: Boolean, isSaving: Boolean, onOpen: (String) -> Unit) {
    Section(stringResource(R.string.lists_title), Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp).testTag("lists")) {
        Text(stringResource(R.string.lists_text))
        if (content.cards.isEmpty()) Small(stringResource(if (connected) R.string.killers_reading else R.string.lists_not_connected))
        content.cards.forEach { card ->
            Column(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(card.id) }.testTag("list:${card.id}").padding(vertical = 8.dp),
            ) {
                Text(card.title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                Small(card.summary)
                if (card.lost > 0) {
                    Text(stringResource(R.string.list_lost_card, card.lost), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        VendorScreens(content.screens)
        if (content.cards.isNotEmpty()) BackupButtons(connected, isSaving)
    }
}

/** Экраны, где разрешения раздаёт сама прошивка. */
@Composable
private fun VendorScreens(screens: List<ScreenButton>) {
    if (screens.isEmpty()) return
    val context = LocalContext.current
    var closed by rememberSaveable { mutableStateOf<String?>(null) }
    Small(stringResource(R.string.lists_vendor_text))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        screens.forEach { (screen, app) ->
            OutlinedButton(onClick = { closed = app.takeUnless { open(context, screen) } }) { Text(stringResource(R.string.lists_vendor_open, app)) }
        }
    }
    closed?.let { Text(stringResource(R.string.lists_vendor_closed, it), color = MaterialTheme.colorScheme.error) }
}

private fun open(context: android.content.Context, screen: VendorScreen) = SettingsScreens.screen(context, screen.packageName, screen.activity)

/** Экран выбора, один и тот же для всех списков. */
@Composable
internal fun ListScreen(list: OpenList, model: ListsViewModel, connected: Boolean) {
    val isSaving by model.isSaving.collectAsStateWithLifecycle()
    var query by rememberSaveable(list.id) { mutableStateOf("") }
    var asksToLeave by rememberSaveable { mutableStateOf(false) }
    var asksToSave by rememberSaveable { mutableStateOf(false) }
    var asksToReset by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // Список могли изменить на экране самого приложения, пока AntiKiller был свёрнут.
    LifecycleResumeEffect(list.id) {
        model.refresh()
        onPauseOrDispose {}
    }
    val leave = { if (list.isChanged) asksToLeave = true else model.close() }
    BackHandler(onBack = leave)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = leave) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.action_back)) }
                Text(list.title, Modifier.weight(1f).padding(end = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            }
            if (isSaving || !list.isComplete) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("apps")) {
                item(key = "text") {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(list.text, style = MaterialTheme.typography.bodyMedium)
                        if (!connected) Text(stringResource(R.string.killers_connect_to_change), color = MaterialTheme.colorScheme.error)
                        list.notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                        if (list.lost.isNotEmpty()) LostNote(list, canChange = connected && !isSaving, model)
                        list.editor?.let { editor ->
                            Button(onClick = { SettingsScreens.own(context, editor.screen) }) { Text(stringResource(R.string.switch_open, editor.app)) }
                        }
                        if (list.canReset) {
                            OutlinedButton(onClick = { asksToReset = true }, enabled = connected && !isSaving) { Text(stringResource(R.string.list_reset)) }
                        }
                    }
                }
                val page = list.page ?: return@LazyColumn
                stickyHeader(key = "search") {
                    Surface {
                        Column {
                            OutlinedTextField(
                                query, onValueChange = { query = it; model.search(it) },
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("app-search"),
                                label = { Text(stringResource(R.string.list_search)) }, singleLine = true,
                            )
                            if (list.isEditable) SecondaryTabRow(selectedTabIndex = list.group.ordinal) {
                                AppGroup.entries.forEach { group ->
                                    MaterialTab(
                                        selected = list.group == group, onClick = { model.show(group) },
                                        text = { Text(stringResource(group.titleRes, page.counts[group] ?: 0)) },
                                    )
                                }
                            }
                        }
                    }
                }
                val row: @Composable (ListRow) -> Unit = {
                    AppRow(it, list.isEditable, isEnabled = !isSaving && !it.isFixed, model) { model.toggle(it.packageName) }
                    HorizontalDivider()
                }
                group("saved", page.saved, if (list.isEditable) R.string.list_group_saved else R.string.list_group_view, null, row)
                group("missing", page.missing, R.string.list_group_missing, if (list.isEditable) R.string.list_group_missing_text else R.string.list_group_missing_view, row)
                group("others", page.others, R.string.list_group_others, null, row)
                if (page.isEmpty && list.isComplete) item(key = "nothing") {
                    val isInOtherTab = list.isEditable && page.counts.values.any { it > 0 }
                    Note(stringResource(if (query.isBlank()) R.string.list_empty else if (isInOtherTab) R.string.list_in_other_tab else R.string.list_nothing_found))
                }
                if (list.processes.isNotEmpty() && query.isBlank()) item(key = "processes") {
                    GroupTitle(stringResource(R.string.list_group_processes), stringResource(if (list.isEditable) R.string.list_group_processes_text else R.string.list_group_processes_view))
                    list.processes.forEach { Note(it) }
                }
                item(key = "end") { Spacer(Modifier.height(16.dp)) }
            }
            if (list.isChanged) SaveBar(list, canSave = connected && !isSaving, onSave = { asksToSave = true }, onForget = model::forget)
        }
    }

    if (asksToSave) SaveDialog(list, onConfirm = { model.save(list) }, onDismiss = { asksToSave = false })
    if (asksToReset) ConfirmDialog(
        stringResource(R.string.list_reset_title), stringResource(R.string.list_reset_text), stringResource(R.string.list_reset),
        onConfirm = { model.reset(list) }, onDismiss = { asksToReset = false },
    )
    if (asksToLeave) ConfirmDialog(
        stringResource(R.string.list_leave_title), stringResource(R.string.list_leave_text), stringResource(R.string.list_leave),
        onConfirm = model::close, onDismiss = { asksToLeave = false },
    )
}

/** Прошивка составила список заново: вернуть сделанное или забыть о нём, решает владелец. */
@Composable
private fun LostNote(list: OpenList, canChange: Boolean, model: ListsViewModel) {
    Text(stringResource(R.string.list_lost, list.lost.joinToString()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { model.bringBack(list) }, enabled = canChange) { Text(stringResource(R.string.list_bring_back)) }
        TextButton(onClick = { model.letGo(list) }) { Text(stringResource(R.string.list_let_go)) }
    }
}

private fun LazyListScope.group(key: String, rows: List<ListRow>, title: Int, text: Int?, row: @Composable (ListRow) -> Unit) {
    if (rows.isEmpty()) return
    item(key = "group:$key") { GroupTitle(stringResource(title), text?.let { stringResource(it) }) }
    items(rows, key = { it.packageName }) { row(it) }
}

@Composable
private fun AppRow(row: ListRow, isEditable: Boolean, isEnabled: Boolean, model: ListsViewModel, onToggle: () -> Unit) {
    val choice = if (isEditable) Modifier.toggleable(row.isChecked, isEnabled, Role.Checkbox) { onToggle() } else Modifier
    Row(
        choice.fillMaxWidth().testTag("app:${row.packageName}").padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (row.isInstalled) AppIcon(row.packageName, model)
        Column(Modifier.weight(1f)) {
            Text(row.name, style = MaterialTheme.typography.bodyLarge)
            if (row.name != row.packageName) Small(row.packageName)
            if (row.isFixed) Small(stringResource(R.string.list_fixed))
        }
        if (isEditable) Checkbox(row.isChecked, onCheckedChange = null, enabled = isEnabled)
    }
}

@Composable
private fun AppIcon(packageName: String, model: ListsViewModel) {
    val size = with(LocalDensity.current) { ICON.roundToPx() }
    val icon by produceState<ImageBitmap?>(null, packageName) { value = model.icon(packageName, size) }
    Box(Modifier.size(ICON)) { icon?.let { Image(it, contentDescription = null, Modifier.fillMaxSize()) } }
}

@Composable
private fun SaveBar(list: OpenList, canSave: Boolean, onSave: () -> Unit, onForget: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.list_changes, list.added.size, list.removed.size))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onForget) { Text(stringResource(R.string.action_cancel)) }
                Button(onClick = onSave, enabled = canSave) { Text(stringResource(R.string.list_save)) }
            }
        }
    }
}

/** Перед записью видно, что именно изменится. */
@Composable
private fun SaveDialog(list: OpenList, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.list_save_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (list.added.isNotEmpty()) Text(stringResource(R.string.list_added, list.added.values.joinToString()))
                if (list.removed.isNotEmpty()) Text(stringResource(R.string.list_removed, list.removed.values.joinToString()))
                list.warnings.forEach { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(stringResource(R.string.list_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Чем закончилась запись. Показывается и тогда, когда список уже закрыт. */
@Composable
internal fun SavedDialog(outcome: ListOutcome, appName: (String) -> String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            val title = when (outcome) {
                is ListOutcome.Saved, is ListOutcome.NoBackground -> R.string.list_saved_title
                is ListOutcome.NotRemoved -> R.string.list_not_removed_title
                else -> R.string.list_not_saved_title
            }
            Text(stringResource(title))
        },
        text = { Text(outcomeText(outcome, appName), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

/** Чем закончилось восстановление из файла: по каждому списку отдельно. */
@Composable
internal fun RestoredDialog(outcomes: List<ListOutcome>, model: ListsViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (outcomes.all { it is ListOutcome.Saved }) R.string.backup_restored_title else R.string.backup_partly_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                outcomes.forEach { outcome ->
                    Column {
                        Text(model.listTitle(outcome.id), style = MaterialTheme.typography.titleSmall)
                        Text(outcomeText(outcome, model::appName))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun outcomeText(outcome: ListOutcome, appName: (String) -> String): String {
    fun names(packages: Set<String>) = packages.joinToString { appName(it) }
    return when (outcome) {
        is ListOutcome.Saved -> stringResource(if (outcome.isBuiltIn) R.string.list_saved_built_in else R.string.list_saved_text)
        is ListOutcome.NotSaved -> stringResource(R.string.list_not_saved_text, names(outcome.wrong))
        is ListOutcome.NotRemoved -> stringResource(R.string.list_not_removed, names(outcome.packages))
        is ListOutcome.NoBackground -> stringResource(R.string.list_no_background, names(outcome.packages))
        is ListOutcome.NoConnection -> stringResource(R.string.list_no_connection)
        is ListOutcome.NoSpace -> stringResource(R.string.list_no_space)
    }
}

private val AppGroup.titleRes
    get() = when (this) {
        AppGroup.OWN -> R.string.list_own
        AppGroup.SYSTEM -> R.string.list_system
    }

private val ICON = 40.dp
