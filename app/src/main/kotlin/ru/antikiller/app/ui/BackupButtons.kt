package ru.antikiller.app.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.antikiller.app.R
import ru.antikiller.app.lists.PhoneList

private const val JSON = "application/json"

/** Файл со списками: сохранить и восстановить. */
@Composable
internal fun BackupButtons(connected: Boolean, isSaving: Boolean, model: BackupViewModel = viewModel()) {
    val configuration = LocalConfiguration.current
    val step by model.step.collectAsStateWithLifecycle()
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON)) { uri -> uri?.let { model.write(it, configuration) } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.read(it, configuration) } }
    fun pick(launch: () -> Unit) = try {
        launch()
    } catch (_: ActivityNotFoundException) {
        model.noPicker()
    }

    Small(stringResource(R.string.backup_text))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { if (model.hasMarks()) pick { create.launch(BackupViewModel.fileName()) } }, enabled = !isSaving) { Text(stringResource(R.string.backup_save)) }
        // Не все хранилища знают, что такое JSON, поэтому показываем любые файлы.
        OutlinedButton(onClick = { pick { open.launch(arrayOf("*/*")) } }, enabled = connected && !isSaving) { Text(stringResource(R.string.backup_restore)) }
    }
    when (val shown = step) {
        null -> Unit
        is BackupStep.Preview -> RestoreDialog(shown, connected, onConfirm = { model.restore(shown, it) }, onDismiss = model::close)
        is BackupStep.Written -> Result(R.string.backup_written_title, stringResource(R.string.backup_written, shown.lists, shown.apps), model::close)
        BackupStep.NothingToSave -> Result(R.string.backup_not_written_title, stringResource(R.string.backup_nothing), model::close)
        BackupStep.NotWritten -> Result(R.string.backup_not_written_title, stringResource(R.string.backup_not_written), model::close)
        BackupStep.NotRead -> Result(R.string.backup_not_read_title, stringResource(R.string.backup_not_read), model::close)
        BackupStep.NotOurs -> Result(R.string.backup_not_read_title, stringResource(R.string.backup_not_ours), model::close)
        BackupStep.NoPicker -> Result(R.string.backup_no_picker_title, stringResource(R.string.backup_no_picker), model::close)
    }
}

@Composable
private fun Result(title: Int, text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

/** До восстановления видно, что изменится в каждом списке. */
@Composable
private fun RestoreDialog(preview: BackupStep.Preview, connected: Boolean, onConfirm: (Boolean) -> Unit, onDismiss: () -> Unit) {
    var isExact by rememberSaveable { mutableStateOf(false) }
    val edits = preview.plan.edits(isExact)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_preview_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("restore"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Small(stringResource(R.string.backup_source, preview.source))
                preview.rows.forEach { row ->
                    Column {
                        Text(row.title, style = MaterialTheme.typography.titleSmall)
                        if (row.add.isNotEmpty()) Text(stringResource(R.string.list_added, row.add.joinToString()))
                        if (isExact && row.extra.isNotEmpty()) Text(stringResource(R.string.list_removed, row.extra.joinToString()))
                        if (row.id !in edits) Text(stringResource(R.string.backup_same))
                        if (row.missing.isNotEmpty()) Small(stringResource(R.string.backup_missing, row.missing.joinToString()))
                    }
                }
                if (preview.absent.isNotEmpty()) Small(stringResource(R.string.backup_absent, preview.absent.joinToString()))
                if (edits[PhoneList.BATTERY]?.added.orEmpty().isNotEmpty()) Small(stringResource(R.string.list_save_background))
                if (preview.rows.any { it.extra.isNotEmpty() }) {
                    SwitchRow(stringResource(R.string.backup_exact), stringResource(R.string.backup_exact_text), isExact) { isExact = it }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(isExact) }, enabled = connected && edits.isNotEmpty()) { Text(stringResource(R.string.backup_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
