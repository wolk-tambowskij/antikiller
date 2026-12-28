package ru.antikiller.app.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.antikiller.analyzer.Risk
import ru.antikiller.app.R
import ru.antikiller.app.codes.HandoverResult
import ru.antikiller.app.codes.HandoverWay
import ru.antikiller.app.codes.ScanProgress

private val RiskSetSaver = listSaver<Set<Risk>, String>(save = { set -> set.map { it.name } }, restore = { list -> list.map(Risk::valueOf).toSet() })

@Composable
fun CodesScreen(model: CodesViewModel = viewModel()) {
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration) { model.onConfiguration(configuration) }

    val content by model.content.collectAsStateWithLifecycle()
    val progress by model.progress.collectAsStateWithLifecycle()
    val isPreparing by model.isPreparing.collectAsStateWithLifecycle()
    val pending by model.pending.collectAsStateWithLifecycle()
    val connected by model.isConnected.collectAsStateWithLifecycle()
    val lastRun by model.lastRun.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var risks by rememberSaveable(stateSaver = RiskSetSaver) { mutableStateOf(emptySet()) }
    var withOther by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current

    val shown = content ?: return
    val rows = remember(shown, query, risks, withOther) { shown.rows.visible(query, risks, withOther) }

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 840.dp).fillMaxSize().testTag("codes")) {
            item(key = "scan") { ScanCard(shown, progress, isPreparing, connected, onScan = model::scan, onCancel = model::cancelScan) }
            item(key = "filters") {
                Filters(
                    query, { query = it }, risks, { risks = it },
                    otherVariants = shown.rows.count { it.isOtherVariant }, withOther, { withOther = it },
                )
            }
            if (!model.hasPhoneApp) item(key = "no-phone-app") { Note(stringResource(R.string.codes_no_phone_app)) }
            if (rows.isEmpty()) item(key = "nothing") { Note(stringResource(R.string.codes_nothing)) }
            for ((packageName, group) in rows.groupBy { it.entry.found.packageName }) {
                item(key = "app:$packageName") { GroupTitle(group.first().app, packageName.takeIf { it != "*" }) }
                items(group, key = { it.entry.id }) { row ->
                    CodeItem(
                        row,
                        isExpanded = expanded == row.entry.id,
                        canRun = model.hasPhoneApp,
                        lastRun = lastRun?.takeIf { it.number == row.entry.dial?.text }?.text,
                        onToggle = {
                            // Иначе после возврата из «Телефона» клавиатура закроет ответ, а список прыгнет к полю поиска.
                            focus.clearFocus()
                            expanded = row.entry.id.takeIf { it != expanded }
                        },
                        onSend = { way ->
                            focus.clearFocus()
                            model.send(row.entry, way)
                        },
                    )
                    HorizontalDivider()
                }
            }
            problems(shown.problems)
        }
    }
    pending?.let { WarningDialog(it, onConfirm = model::confirm, onDismiss = model::dismiss) }
    ResultMessage(model)
}

@Composable
private fun ScanCard(
    content: CodesContent,
    progress: ScanProgress?,
    isPreparing: Boolean,
    connected: Boolean,
    onScan: () -> Unit,
    onCancel: () -> Unit,
) {
    val scan = content.scan
    Section(stringResource(R.string.codes_title), Modifier.padding(16.dp)) {
        if (progress != null) {
            Text(stringResource(R.string.codes_scanning, progress.done, progress.total))
            LinearProgressIndicator(
                progress = { if (progress.total == 0) 0f else progress.done.toFloat() / progress.total },
                modifier = Modifier.fillMaxWidth(),
            )
            Small(progress.packageName)
            OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
            return@Section
        }
        if (isPreparing) {
            Text(stringResource(R.string.codes_preparing))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Section
        }
        if (scan == null) {
            Text(stringResource(R.string.codes_intro))
        } else {
            val count = content.rows.count { !it.isOtherVariant }
            Text(pluralStringResource(R.plurals.codes_found, count, count))
            if (!scan.isComplete) Text(stringResource(R.string.codes_incomplete), color = MaterialTheme.colorScheme.error)
            if (!scan.hadShell) Small(stringResource(if (connected) R.string.codes_rescan_with_shell else R.string.codes_without_shell))
        }
        Button(onClick = onScan) { Text(stringResource(if (scan == null) R.string.codes_scan else R.string.codes_rescan)) }
    }
}

@Composable
private fun Filters(
    query: String,
    onQuery: (String) -> Unit,
    risks: Set<Risk>,
    onRisks: (Set<Risk>) -> Unit,
    otherVariants: Int,
    withOther: Boolean,
    onWithOther: (Boolean) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            label = { Text(stringResource(R.string.codes_search)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Risk.entries.forEach { risk ->
                FilterChip(
                    selected = risk in risks,
                    onClick = { onRisks(if (risk in risks) risks - risk else risks + risk) },
                    label = { Text(stringResource(risk.labelRes)) },
                )
            }
        }
        if (otherVariants > 0) {
            SwitchRow(
                stringResource(R.string.codes_other_variants, otherVariants),
                stringResource(R.string.codes_other_variants_text),
                withOther, onWithOther,
            )
        }
    }
}

@Composable
private fun GroupTitle(app: String, packageName: String?) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp)) {
        Text(
            app,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() },
        )
        packageName?.takeIf { it != app }?.let { Small(it) }
    }
}

/** Код нельзя выделить и скопировать в обход предупреждения, поэтому это простой текст. */
@Composable
private fun CodeItem(
    row: CodeRow,
    isExpanded: Boolean,
    canRun: Boolean,
    lastRun: String?,
    onToggle: () -> Unit,
    onSend: (HandoverWay) -> Unit,
) {
    val dial = row.entry.dial
    Column(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = stringResource(if (isExpanded) R.string.action_collapse else R.string.action_expand), onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("code:${row.entry.found.code}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(dial?.text ?: row.entry.found.code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium)
            RiskBadge(row.entry.risk)
        }
        Text(row.name, style = MaterialTheme.typography.bodyLarge)
        Text(
            row.description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (isExpanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
        row.state?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        if (!isExpanded) return@Column

        if (row.isAutomatic) Small(stringResource(R.string.code_automatic))
        row.source?.let { Small(it) }
        if (dial == null) {
            Small(stringResource(R.string.code_no_format))
            return@Column
        }
        if (!dial.isConfirmed) Small(stringResource(R.string.code_format_unconfirmed))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canRun) FilledTonalButton(onClick = { onSend(HandoverWay.RUN) }) { Text(stringResource(R.string.code_run)) }
            OutlinedButton(onClick = { onSend(HandoverWay.CLIPBOARD) }) { Text(stringResource(R.string.code_copy)) }
        }
        lastRun?.let { Text(it, Modifier.testTag("last-run"), style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun RiskBadge(risk: Risk) {
    val colors = MaterialTheme.colorScheme
    val dark = isSystemInDarkTheme()
    val (container, text) = when (risk) {
        Risk.VIEW -> colors.secondaryContainer to colors.onSecondaryContainer
        Risk.UNVERIFIED -> colors.surfaceContainerHighest to colors.onSurface
        // В теме нет жёлтого, а «меняет настройки» не должно выглядеть как «опасно».
        Risk.CHANGES_SETTINGS -> if (dark) Color(0xFF5C4300) to Color(0xFFFFDEA6) else Color(0xFFFFDEA6) to Color(0xFF271900)
        Risk.DANGER -> colors.errorContainer to colors.onErrorContainer
    }
    Surface(color = container, contentColor = text, shape = MaterialTheme.shapes.small) {
        Text(stringResource(risk.labelRes), Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
    }
}

private fun LazyListScope.problems(problems: List<ProblemRow>) {
    if (problems.isEmpty()) return
    item(key = "problems") {
        Column(Modifier.padding(16.dp).padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.problems_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Small(stringResource(R.string.problems_text))
        }
    }
    items(problems, key = { "problem:${it.packageName}" }) { problem ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(problem.app, style = MaterialTheme.typography.bodyLarge)
            Small(problem.packageName)
            Text(problem.text, style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
    }
}

/**
 * Предупреждение перед передачей рискованного кода. Главная кнопка отменяет; кнопка передачи
 * включается только отдельной отметкой. Касание мимо и «Назад» означают отмену. Отметка не
 * запоминается: на каждую передачу нужна своя.
 */
@Composable
private fun WarningDialog(pending: PendingHandover, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var understood by remember(pending) { mutableStateOf(false) }
    val code = pending.entry.dial?.text.orEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("warning"),
        title = {
            Text(
                stringResource(
                    when (pending.entry.risk) {
                        Risk.DANGER -> R.string.warning_title_danger
                        Risk.CHANGES_SETTINGS -> R.string.warning_title_settings
                        else -> R.string.warning_title_unverified
                    },
                    code,
                ),
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                pending.warning.forEach { Text(it) }
                Text(stringResource(if (pending.way == HandoverWay.RUN) R.string.warning_next_run else R.string.warning_next_copy))
                Row(
                    Modifier.fillMaxWidth().toggleable(value = understood, role = Role.Checkbox, onValueChange = { understood = it }),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = understood, onCheckedChange = null, modifier = Modifier.padding(vertical = 12.dp))
                    Text(stringResource(R.string.warning_understood))
                }
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        dismissButton = {
            TextButton(onClick = onConfirm, enabled = understood) {
                Text(stringResource(if (pending.way == HandoverWay.RUN) R.string.code_run else R.string.code_copy))
            }
        },
    )
}

@Composable
private fun ResultMessage(model: CodesViewModel) {
    val context = LocalContext.current
    val result by model.result.collectAsStateWithLifecycle()
    LaunchedEffect(result) {
        val (way, outcome) = result ?: return@LaunchedEffect
        val text = when {
            outcome == HandoverResult.NO_PHONE_APP -> R.string.codes_phone_failed
            outcome == HandoverResult.NO_FORMAT -> R.string.code_no_format
            // С Android 13 система сама показывает, что скопировано.
            way == HandoverWay.CLIPBOARD && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> R.string.code_copied
            else -> null
        }
        if (text != null) Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        model.resultShown()
    }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Small(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
