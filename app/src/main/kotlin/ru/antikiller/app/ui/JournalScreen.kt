package ru.antikiller.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ru.antikiller.adb.journal.JournalEntry
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.app.R
import ru.antikiller.app.graph
import ru.antikiller.app.journal.JournalExport
import ru.antikiller.app.journal.TextShare
import ru.antikiller.app.report.FirmwareReport

@Composable
fun JournalScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val journal = context.graph.journal
    val entries by journal.entries.collectAsStateWithLifecycle()
    val newestFirst = remember(entries) { entries.asReversed() }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.journal_privacy), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { scope.launch { JournalExport.share(context, entries) } }, enabled = entries.isNotEmpty()) {
                            Text(stringResource(R.string.journal_share))
                        }
                        TextButton(onClick = { confirmClear = true }, enabled = entries.isNotEmpty()) {
                            Text(stringResource(R.string.journal_clear))
                        }
                    }
                    if (entries.isEmpty()) Text(stringResource(R.string.journal_empty))
                }
            }
            item { ReportCard() }
            items(newestFirst, key = { it.id }) { entry ->
                if (entry.event != null) EventRow(entry) else CommandRow(entry)
                HorizontalDivider()
            }
        }
    }
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.journal_clear_title),
            text = stringResource(R.string.journal_clear_text),
            confirm = stringResource(R.string.journal_clear),
            onConfirm = journal::clear,
            onDismiss = { confirmClear = false },
        )
    }
}

/** Отчёт о прошивке: по нему базу можно дополнить для незнакомого телефона. */
@Composable
private fun ReportCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.report_title)
    var isBuilding by remember { mutableStateOf(false) }
    var asksOffline by rememberSaveable { mutableStateOf(false) }
    val connection by context.graph.connection.manager.state.collectAsStateWithLifecycle()
    val share: () -> Unit = {
        isBuilding = true
        scope.launch {
            try {
                TextShare.share(context, FirmwareReport.fileName(), title) { context.graph.report.build(context) }
            } finally {
                isBuilding = false
            }
        }
    }
    Section(title, Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Text(stringResource(R.string.report_text), style = MaterialTheme.typography.bodyMedium)
        if (isBuilding) LinearProgressIndicator(Modifier.fillMaxWidth())
        Button(
            onClick = { if (connection is ConnectionState.Connected) share() else asksOffline = true },
            enabled = !isBuilding,
        ) { Text(stringResource(if (isBuilding) R.string.report_building else R.string.report_share)) }
    }
    if (asksOffline) ConfirmDialog(
        stringResource(R.string.report_offline_title), stringResource(R.string.report_offline_text), stringResource(R.string.report_offline_confirm),
        onConfirm = share, onDismiss = { asksOffline = false },
    )
}

@Composable
private fun EventRow(entry: JournalEntry) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Caption(JournalExport.formatTime(entry.timeMillis))
        Text(entry.event?.let { stringResource(it.labelRes) }.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        entry.detail?.let { Caption(it) }
    }
}

@Composable
private fun CommandRow(entry: JournalEntry) {
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    val failed = entry.error != null || entry.exitCode != 0
    Column(
        Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Caption(
            listOfNotNull(
                JournalExport.formatTime(entry.timeMillis),
                stringResource(R.string.journal_duration, entry.durationMillis),
                stringResource(R.string.journal_changes).takeIf { entry.mutating },
            ).joinToString(" · "),
        )
        Text(entry.command.orEmpty(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
        Text(
            entry.error?.let { stringResource(R.string.journal_error, it) }
                ?: stringResource(R.string.journal_exit_code, entry.exitCode ?: -1),
            style = MaterialTheme.typography.bodySmall,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
        if (expanded) {
            val output = listOf(entry.stdout, entry.stderr).filter { it.isNotBlank() }.joinToString("\n") { it.trimEnd() }
            SelectionContainer {
                Text(
                    output.ifEmpty { stringResource(R.string.journal_no_output) },
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (entry.truncated) Caption(stringResource(R.string.journal_truncated, entry.stdoutBytes))
        }
    }
}

@Composable
private fun Caption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
