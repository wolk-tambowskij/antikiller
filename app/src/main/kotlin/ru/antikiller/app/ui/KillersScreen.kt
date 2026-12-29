package ru.antikiller.app.ui

import android.text.format.DateUtils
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.antikiller.adb.system.ProcessLimit
import ru.antikiller.analyzer.killers.DisableLevel
import ru.antikiller.app.R
import ru.antikiller.app.connection.SettingsScreens
import ru.antikiller.app.killers.CheckVerdict
import ru.antikiller.app.killers.DisableWay
import ru.antikiller.app.killers.KillerOutcome
import ru.antikiller.app.killers.KillerWork
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.SwitchState
import java.text.DateFormat

@Composable
fun KillersScreen(model: KillersViewModel = viewModel(), listsModel: ListsViewModel = viewModel()) {
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration) {
        model.onConfiguration(configuration)
        listsModel.onConfiguration(configuration)
    }

    val content by model.content.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val connection by model.connection.collectAsStateWithLifecycle()
    val pending by model.pending.collectAsStateWithLifecycle()
    val outcome by model.outcome.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var asksReboot by rememberSaveable { mutableStateOf(false) }
    val lists by listsModel.content.collectAsStateWithLifecycle()
    val openList by listsModel.open.collectAsStateWithLifecycle()
    // Живёт снаружи обоих экранов: после возвращения из списка исключений вкладка остаётся на том же месте.
    val scroll = rememberLazyListState()

    val shown = content ?: return
    val connected = connection != null
    val listOutcome by listsModel.outcome.collectAsStateWithLifecycle()
    val restored by listsModel.restored.collectAsStateWithLifecycle()
    val isSaving by listsModel.isSaving.collectAsStateWithLifecycle()
    listOutcome?.let { SavedDialog(it, listsModel::appName, listsModel::outcomeShown) }
    restored?.let { RestoredDialog(it, listsModel, listsModel::outcomeShown) }
    openList?.let { return ListScreen(it, listsModel, connected) }
    // Пока идёт одно действие, начинать другое нельзя. Простое чтение ничему не мешает.
    val canChange = connected && work !is KillerWork.Changing && work !is KillerWork.Scanning

    val item: @Composable (KillerRow) -> Unit = { row ->
        KillerItem(
            row,
            isExpanded = expanded == row.packageName,
            canChange = canChange,
            isRoot = connection?.isRoot == true,
            onToggle = { expanded = row.packageName.takeIf { it != expanded } },
            onDisable = { way -> model.askToDisable(row, way) },
            onEnable = { model.enable(row.packageName) },
            onKeep = { model.keepEnabled(row.packageName) },
            onProperty = model::setProperty,
            onSwitch = { model.setSwitch(row.packageName, it) },
            onStop = { model.stopProcess(row.packageName) },
            onList = lists.cards.find { it.packageName == row.packageName }?.let { { listsModel.open(it.id) } },
        )
        HorizontalDivider()
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 840.dp).fillMaxSize().testTag("killers"), scroll) {
            item(key = "status") { StatusCard(shown, work, connected, onScan = model::scan, onCancel = model::cancelScan) }
            if (shown.status.isRebootNeeded) item(key = "reboot") { RebootCard(connected) { asksReboot = true } }
            if (shown.status.readMillis != null) item(key = "limit") {
                LimitCard(shown.status.limit, shown.isLimitBack, canChange, onReset = model::resetLimit)
            }
            item(key = "lists") { ListsSection(lists, connected, isSaving, onOpen = listsModel::open) }
            group("known", shown.known, R.string.killers_known, null, item)
            group("suspicions", shown.suspicions, R.string.killers_suspicions, R.string.killers_suspicions_text, item)
            group("untouchable", shown.untouchable, R.string.killers_untouchable, R.string.killers_untouchable_text, item)
            if (shown.otherKills.isNotEmpty()) item(key = "other") {
                GroupTitle(stringResource(R.string.kills_other), stringResource(R.string.kills_other_text))
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    shown.otherKills.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            item(key = "end") { Spacer(Modifier.height(16.dp).testTag("killers-end")) }
        }
    }
    pending?.let { DisableDialog(it, onConfirm = model::confirm, onDismiss = model::dismiss) }
    if (asksReboot) {
        ConfirmDialog(
            stringResource(R.string.reboot_title), stringResource(R.string.reboot_text), stringResource(R.string.reboot_now),
            onConfirm = model::reboot, onDismiss = { asksReboot = false },
        )
    }
    outcome?.let { OutcomeDialog(it, shown, model) }
}

private fun LazyListScope.group(key: String, rows: List<KillerRow>, title: Int, text: Int?, item: @Composable (KillerRow) -> Unit) {
    if (rows.isEmpty()) return
    item(key = "group:$key") { GroupTitle(stringResource(title), text?.let { stringResource(it) }) }
    items(rows, key = { it.packageName }) { item(it) }
}

@Composable
private fun StatusCard(content: KillersContent, work: KillerWork?, connected: Boolean, onScan: () -> Unit, onCancel: () -> Unit) {
    val status = content.status
    Section(stringResource(R.string.killers_title), Modifier.padding(16.dp)) {
        if (work is KillerWork.Scanning) {
            val progress = work.progress
            Text(stringResource(R.string.codes_scanning, progress.done, progress.total))
            LinearProgressIndicator(
                progress = { if (progress.total == 0) 0f else progress.done.toFloat() / progress.total },
                modifier = Modifier.fillMaxWidth(),
            )
            Small(progress.packageName)
            OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
            return@Section
        }
        if (work != null) {
            Text(stringResource(if (work is KillerWork.Reading) R.string.killers_reading else R.string.killers_changing))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Section
        }
        val isScanned = status.code.isComplete
        val count = content.known.size + content.suspicions.size
        Text(
            when {
                !isScanned -> stringResource(R.string.killers_intro)
                count == 0 -> stringResource(R.string.killers_none)
                else -> stringResource(R.string.killers_found, content.known.size, content.suspicions.size)
            },
        )
        val unreadable = status.code.unreadable
        if (unreadable.isNotEmpty()) Small(stringResource(R.string.killers_unreadable, unreadable.joinToString()))
        if (status.isFirmwareNew) Text(stringResource(R.string.watch_firmware), color = MaterialTheme.colorScheme.primary)
        status.readMillis?.let { Small(stringResource(R.string.killers_read, DateUtils.formatSameDayTime(it, System.currentTimeMillis(), DateFormat.MEDIUM, DateFormat.SHORT).toString())) }
        content.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        content.idle?.let { Text(it) }
        if (status.isAllOff) Text(stringResource(R.string.killers_all_off), color = MaterialTheme.colorScheme.primary)
        if (!connected && status.isCheckAwaited) Text(stringResource(R.string.killers_check_awaited), color = MaterialTheme.colorScheme.primary)
        else if (!connected) Small(stringResource(R.string.killers_not_connected))
        if (status.hasProfiles) Small(stringResource(R.string.killers_profiles))
        Button(onClick = onScan) { Text(stringResource(if (isScanned) R.string.codes_rescan else R.string.killers_scan)) }
    }
}

@Composable
private fun RebootCard(connected: Boolean, onReboot: () -> Unit) {
    Section(stringResource(R.string.reboot_card_title), Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Text(stringResource(R.string.reboot_card_text))
        if (connected) Button(onClick = onReboot) { Text(stringResource(R.string.reboot_now)) }
        else Small(stringResource(R.string.reboot_by_hand))
    }
}

@Composable
private fun LimitCard(limit: ProcessLimit?, isBack: Boolean, canChange: Boolean, onReset: () -> Unit) {
    val padding = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)
    val override = limit?.override
    if (override == null) {
        Box(padding.padding(horizontal = 16.dp)) {
            Small(if (limit == null) stringResource(R.string.limit_unknown) else stringResource(R.string.limit_none, limit.current))
        }
        return
    }
    val container = if (limit.isHidden) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer
    Section(stringResource(if (limit.isHidden) R.string.limit_hidden_title else R.string.limit_visible_title, override), padding, container) {
        Text(stringResource(if (limit.isHidden) R.string.limit_hidden_text else R.string.limit_visible_text))
        if (isBack) Text(stringResource(R.string.limit_back))
        Button(onClick = onReset, enabled = canChange) { Text(stringResource(R.string.limit_reset)) }
    }
}

@Composable
private fun KillerItem(
    row: KillerRow,
    isExpanded: Boolean,
    canChange: Boolean,
    isRoot: Boolean,
    onToggle: () -> Unit,
    onDisable: (DisableWay) -> Unit,
    onEnable: () -> Unit,
    onKeep: () -> Unit,
    onProperty: (String, Boolean) -> Unit,
    onSwitch: (Boolean) -> Unit,
    onStop: () -> Unit,
    /** Открыть список исключений этого механизма, если он есть. */
    onList: (() -> Unit)?,
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = stringResource(if (isExpanded) R.string.action_collapse else R.string.action_expand), onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("killer:${row.packageName}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(row.name, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StateBadge(row)
                if (row.isRunning != null && !row.entry.isProtected) ProcessBadge(row.isRunning)
            }
        }
        if (row.name != row.packageName) Small(row.packageName)
        Text(
            row.does,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (isExpanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        row.verdict?.let { verdict ->
            Text(
                stringResource(verdict.textRes),
                style = MaterialTheme.typography.bodyMedium,
                color = when (verdict) {
                    CheckVerdict.CAME_BACK, CheckVerdict.STILL_WORKS, CheckVerdict.SWITCH_IS_ON -> MaterialTheme.colorScheme.error
                    CheckVerdict.OFF -> MaterialTheme.colorScheme.primary
                    CheckVerdict.IDLE_PROCESS, CheckVerdict.SWITCH_UNKNOWN, CheckVerdict.REBOOT_NEEDED -> Color.Unspecified
                },
            )
        }
        if (row.isUnread) Text(stringResource(R.string.killer_unread), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        row.kills?.let { Small(it) }
        if (!isExpanded) return@Column

        if (row.facts.isNotEmpty()) Text(row.facts.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
        row.code?.let { Small(it) }
        Small(row.basis)
        row.phones?.let { Small(stringResource(R.string.killer_phones, it)) }
        if (!row.entry.isProtected) {
            Text(stringResource(row.entry.level.labelRes), style = MaterialTheme.typography.bodyMedium)
            Text(row.loss, style = MaterialTheme.typography.bodyMedium)
        } else if (row.entry.level == DisableLevel.KEEP) {
            Text(row.loss, style = MaterialTheme.typography.bodyMedium)
        }
        if (row.entry.signature?.verified == false) Small(stringResource(R.string.killer_not_verified))
        row.properties.forEach { property ->
            if (isRoot) SwitchRow(property.title, property.name, property.isOn) { onProperty(property.name, it) }
            else Small(stringResource(if (property.isOn) R.string.property_on else R.string.property_off, property.title, property.name))
        }
        if (row.properties.isNotEmpty() && !isRoot) Small(stringResource(R.string.property_needs_root))
        row.isSwitchOn?.let { isOn ->
            SwitchRow(stringResource(R.string.killer_switch, row.name), stringResource(R.string.killer_switch_text), isOn, enabled = canChange && !row.entry.isProtected, onSwitch)
        }
        if (row.isSwitchedBack) Text(stringResource(R.string.killer_switched_back), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (row.canStop && row.isRunning == true) Small(stringResource(if (row.canRemove) R.string.stop_hint else R.string.stop_hint_removed))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (row.canDisable) {
                FilledTonalButton(onClick = { onDisable(DisableWay.DISABLE) }, enabled = canChange) {
                    Text(stringResource(if (row.entry.state == PackageState.ENABLED) R.string.killer_disable else R.string.killer_stop_switch))
                }
            }
            if (row.canStop) {
                FilledTonalButton(onClick = onStop, enabled = canChange && row.isRunning == true) { Text(stringResource(R.string.killer_stop_process)) }
            }
            if (row.canRemove) {
                FilledTonalButton(onClick = { onDisable(DisableWay.REMOVE) }, enabled = canChange) { Text(stringResource(R.string.killer_remove)) }
            }
            if (row.canEnable) {
                OutlinedButton(onClick = onEnable, enabled = canChange) { Text(stringResource(R.string.killer_enable)) }
            }
            if (row.verdict == CheckVerdict.CAME_BACK || row.isSwitchedBack) OutlinedButton(onClick = onKeep) { Text(stringResource(R.string.killer_keep)) }
            if (onList != null) OutlinedButton(onClick = onList) { Text(stringResource(R.string.killer_list)) }
            OutlinedButton(onClick = { row.settings?.let { SettingsScreens.own(context, it) } }, enabled = row.canOpenSettings) {
                Text(stringResource(R.string.killer_settings))
            }
        }
        if (row.settings == null) Small(stringResource(R.string.killer_settings_none))
        else if (!row.canOpenSettings) Small(stringResource(R.string.killer_settings_off))
        if (!canChange && (row.canDisable || row.canEnable)) Small(stringResource(R.string.killers_connect_to_change))
    }
}

/** Процесс бывает и у отключённого приложения, поэтому он виден сразу, а не только в подробностях. */
@Composable
private fun ProcessBadge(isRunning: Boolean) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = if (isRunning) cautionColors() else colors.surfaceContainerHighest to colors.onSurface
    Badge(stringResource(if (isRunning) R.string.process_running else R.string.process_absent), container, content)
}

@Composable
private fun StateBadge(row: KillerRow) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when {
        row.entry.state != PackageState.ENABLED -> colors.secondaryContainer to colors.onSecondaryContainer
        row.entry.isProtected -> colors.surfaceContainerHighest to colors.onSurface
        row.entry.level == DisableLevel.RECOMMENDED -> colors.errorContainer to colors.onErrorContainer
        else -> cautionColors()
    }
    Badge(stringResource(row.entry.state.labelRes), container, content)
}

/** Что пропадёт и как вернуть. Для незнакомого приложения нужна ещё и отдельная отметка. */
@Composable
private fun DisableDialog(pending: PendingDisable, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val row = pending.row
    var understood by remember(pending) { mutableStateOf(!row.needsWarning) }
    val isRemoval = pending.way == DisableWay.REMOVE
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("disable"),
        title = { Text(stringResource(if (isRemoval) R.string.remove_title else R.string.disable_title, row.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(row.loss)
                if (row.entry.signature?.verified != true) Text(stringResource(R.string.killer_not_verified))
                if (row.entry.signature?.switchOff != null && !isRemoval) Text(stringResource(R.string.disable_switch_first))
                Text(stringResource(if (isRemoval) R.string.remove_text else R.string.disable_reversible))
                if (isRemoval && row.isRunning != null) Text(stringResource(if (row.isRunning) R.string.remove_running else R.string.remove_optional))
                if (row.needsWarning) UnderstoodRow(understood) { understood = it }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = understood) {
                Text(stringResource(if (isRemoval) R.string.killer_remove else R.string.killer_disable))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Итог действия. Там, где нужен следующий шаг владельца, вторая кнопка ведёт к нему. */
@Composable
private fun OutcomeDialog(outcome: KillerOutcome, content: KillersContent, model: KillersViewModel) {
    val context = LocalContext.current
    fun name(packageName: String) = content.find(packageName)?.name ?: packageName
    val close = model::outcomeShown

    @Composable
    fun dialog(title: String, text: String, action: String? = null, dismiss: String? = null, onAction: () -> Unit = {}) = AlertDialog(
        onDismissRequest = close,
        modifier = Modifier.testTag("outcome"),
        title = { Text(title) },
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = { close(); onAction() }) { Text(action ?: stringResource(R.string.action_ok)) }
        },
        dismissButton = if (action == null) null else {
            { TextButton(onClick = close) { Text(dismiss ?: stringResource(R.string.action_cancel)) } }
        },
    )

    when (outcome) {
        is KillerOutcome.Changed -> dialog(
            stringResource(
                when (outcome.state) {
                    PackageState.ENABLED -> R.string.enabled_title
                    PackageState.REMOVED -> R.string.removed_title
                    else -> R.string.disabled_title
                },
                name(outcome.packageName),
            ),
            listOfNotNull(
                stringResource(R.string.switch_not_restored).takeIf { !outcome.isSwitchRestored },
                stringResource(if (outcome.state == PackageState.ENABLED) R.string.enabled_text else R.string.disabled_text),
            ).joinToString("\n\n"),
            stringResource(R.string.reboot_now), stringResource(R.string.reboot_later), model::reboot,
        )
        is KillerOutcome.NotChanged -> dialog(
            stringResource(R.string.not_changed_title), stringResource(R.string.not_changed_text, name(outcome.packageName), outcome.answer.ifEmpty { "–" }),
        )
        is KillerOutcome.SwitchNeeded -> SwitchDialog(outcome, content, model)
        is KillerOutcome.SwitchNotTurned -> content.find(outcome.packageName).let { row ->
            val canOpen = row?.canOpenSettings == true
            dialog(
                stringResource(R.string.not_changed_title),
                stringResource(if (canOpen) R.string.switch_not_turned else R.string.switch_not_turned_off, name(outcome.packageName)),
                stringResource(R.string.switch_open, name(outcome.packageName)).takeIf { canOpen },
            ) { row?.settings?.let { SettingsScreens.own(context, it) } }
        }
        is KillerOutcome.ProcessStopped -> dialog(
            stringResource(R.string.process_stopped_title, name(outcome.packageName)),
            stringResource(if (content.find(outcome.packageName)?.canRemove == true) R.string.process_stopped_text else R.string.process_stopped_removed),
        )
        is KillerOutcome.ProcessStays -> content.find(outcome.packageName).let { row ->
            val what = stringResource(if (outcome.isRestarted) R.string.process_restarted else R.string.process_stays)
            if (row?.canRemove == true) {
                dialog(stringResource(R.string.not_changed_title), what + "\n\n" + stringResource(R.string.process_stays_remove), stringResource(R.string.killer_remove)) {
                    model.askToDisable(row, DisableWay.REMOVE)
                }
            } else {
                dialog(
                    stringResource(R.string.not_changed_title), what + "\n\n" + stringResource(R.string.process_stays_reboot),
                    stringResource(R.string.reboot_now), stringResource(R.string.reboot_later), model::reboot,
                )
            }
        }
        is KillerOutcome.Forbidden -> dialog(name(outcome.packageName), stringResource(R.string.forbidden_text))
        is KillerOutcome.LimitGone -> dialog(stringResource(R.string.limit_gone_title), stringResource(R.string.limit_gone, outcome.limit.current))
        is KillerOutcome.LimitStays -> dialog(
            stringResource(R.string.limit_stays_title), stringResource(R.string.limit_stays, outcome.answer.ifEmpty { "–" }),
            stringResource(R.string.action_open_settings),
        ) { SettingsScreens.processLimit(context) }
        is KillerOutcome.PropertyNotChanged -> dialog(stringResource(R.string.not_changed_title), stringResource(R.string.property_not_changed, outcome.name))
        KillerOutcome.NoConnection -> dialog(stringResource(R.string.no_connection_title), stringResource(R.string.no_connection_text))
        is KillerOutcome.NotRebooted -> dialog(stringResource(R.string.not_changed_title), stringResource(R.string.not_rebooted_text, outcome.answer.ifEmpty { "–" }))
        KillerOutcome.NoSpace -> dialog(stringResource(R.string.not_changed_title), stringResource(R.string.no_space_text))
    }
}

/** Механизм не выключился командой: это делает владелец на его экране, а мы потом проверяем. */
@Composable
private fun SwitchDialog(outcome: KillerOutcome.SwitchNeeded, content: KillersContent, model: KillersViewModel) {
    val context = LocalContext.current
    val row = content.find(outcome.packageName)
    val name = row?.name ?: outcome.packageName
    val cancel = {
        model.outcomeShown()
        if (outcome.wasDisabled) model.leaveDisabled(outcome.packageName, outcome.way)
    }
    AlertDialog(
        onDismissRequest = cancel,
        modifier = Modifier.testTag("switch"),
        title = { Text(stringResource(R.string.switch_title, name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (outcome.state == SwitchState.ON) R.string.switch_is_on else R.string.switch_unknown, name))
                Text(stringResource(R.string.switch_steps, name))
                if (outcome.wasDisabled) Text(stringResource(R.string.switch_was_disabled))
                OutlinedButton(
                    onClick = { row?.settings?.let { SettingsScreens.own(context, it) } ?: SettingsScreens.phone(context) },
                ) { Text(stringResource(R.string.switch_open, name)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { model.outcomeShown(); model.switchedOff(outcome.packageName, outcome.way) }) { Text(stringResource(R.string.switch_done)) }
        },
        dismissButton = {
            TextButton(onClick = cancel) { Text(stringResource(if (outcome.wasDisabled) R.string.switch_leave_disabled else R.string.action_cancel)) }
        },
    )
}
