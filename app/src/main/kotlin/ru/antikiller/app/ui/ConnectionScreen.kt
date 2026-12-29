package ru.antikiller.app.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.antikiller.adb.connect.Availability
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.connect.PairingState
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.app.R
import ru.antikiller.app.connection.BindingStatus
import ru.antikiller.app.connection.SettingsScreens

@Composable
fun ConnectionScreen(model: ConnectionViewModel = viewModel()) {
    val connection by model.connection.collectAsStateWithLifecycle()
    val pairing by model.pairing.collectAsStateWithLifecycle()
    val binding by model.binding.collectAsStateWithLifecycle()
    val restricted by model.restrictedShell.collectAsStateWithLifecycle()
    val phone = model.phone.collectAsStateWithLifecycle().value ?: PhoneState()
    var pairAgain by rememberSaveable { mutableStateOf(false) }

    val needsPairing = connection.failure in setOf(ConnectFailure.PAIRING_REVOKED, ConnectFailure.KEY_DAMAGED)
    val pairingRuns = pairing !is PairingState.Idle && pairing !is PairingState.Paired
    val showWizard = model.supportsWireless && connection !is ConnectionState.Connected &&
        (!phone.paired || pairAgain || needsPairing) || pairingRuns

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).widthIn(max = 640.dp).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StatusCard(connection, onConnect = model::connect, onDisconnect = model::disconnect)
            restricted?.let { RestrictedShellCard(it) }
            if (showWizard) {
                PairingWizard(phone, pairing, model::startPairing, model::submitCode, model::stopPairing)
            }
            if (phone.paired && model.supportsWireless) {
                BindingCard(
                    phone, binding,
                    onAutoRestore = model::setAutoRestore,
                    onKeepKey = model::setKeepKeyForever,
                    onForget = model::forgetPairing,
                )
                if (!showWizard && connection !is ConnectionState.Connected) {
                    TextButton(onClick = { pairAgain = true }) { Text(stringResource(R.string.wizard_again)) }
                }
            }
            if (!model.supportsWireless || phone.preferred == MethodKind.ADB_TCP) TcpCard()
            MethodsCard(phone, onChoose = model::choose)
        }
    }
}

private val ConnectionState.failure: ConnectFailure? get() = (this as? ConnectionState.Failed)?.failure

@Composable
private fun StatusCard(state: ConnectionState, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Section(
        title = when (state) {
            ConnectionState.Idle -> stringResource(R.string.status_idle)
            is ConnectionState.Connecting -> stringResource(R.string.status_connecting, stringResource(state.kind.labelRes))
            is ConnectionState.Connected -> stringResource(R.string.status_connected, stringResource(state.kind.labelRes))
            is ConnectionState.Failed -> stringResource(R.string.status_failed)
        },
        modifier = Modifier.testTag("status"),
        container = when (state) {
            is ConnectionState.Connected -> colors.primaryContainer
            is ConnectionState.Failed -> colors.errorContainer
            else -> colors.surfaceContainer
        },
    ) {
        when (state) {
            ConnectionState.Idle -> Button(onClick = onConnect) { Text(stringResource(R.string.action_connect)) }
            is ConnectionState.Connecting -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    when (state.kind) {
                        MethodKind.WIRELESS_DEBUGGING -> Text(stringResource(R.string.status_hint_trust))
                        MethodKind.ADB_TCP -> Text(stringResource(R.string.status_hint_tcp))
                        else -> Unit
                    }
                }
            }
            is ConnectionState.Connected -> {
                Text(stringResource(if (state.isRoot) R.string.status_connected_root else R.string.status_connected_shell, state.uid))
                OutlinedButton(onClick = onDisconnect) { Text(stringResource(R.string.action_disconnect)) }
            }
            is ConnectionState.Failed -> {
                Text(stringResource(state.failure.messageRes))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onConnect) { Text(stringResource(R.string.action_connect)) }
                    when (state.failure) {
                        ConnectFailure.NO_WIFI -> SettingsButton { SettingsScreens.wifi(context) }
                        ConnectFailure.WIRELESS_DEBUGGING_OFF, ConnectFailure.PORT_NOT_FOUND ->
                            SettingsButton { SettingsScreens.wirelessDebugging(context) }
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsButton(onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick) { Text(stringResource(R.string.action_open_settings)) }
}

@Composable
private fun RestrictedShellCard(shell: RestrictedShell) {
    Section(stringResource(R.string.rights_title), container = MaterialTheme.colorScheme.errorContainer) {
        Text(stringResource(R.string.rights_text, shell.missing.joinToString { it.substringAfterLast('.') }))
        val hint = shell.hint
        if (hint == null) {
            Text(stringResource(R.string.rights_no_hint))
        } else {
            Text(hint.text(LocalConfiguration.current.locales[0].language))
            if (!hint.verified) {
                Text(
                    hint.source?.let { stringResource(R.string.rights_hint_source, it) } ?: stringResource(R.string.rights_hint_unverified),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PairingWizard(
    phone: PhoneState,
    pairing: PairingState,
    onStart: (autoRestore: Boolean, keepKeyForever: Boolean) -> Unit,
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var autoRestore by rememberSaveable { mutableStateOf(true) }
    var keepKey by rememberSaveable { mutableStateOf(true) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asked = true }

    Section(stringResource(R.string.wizard_title), Modifier.testTag("wizard")) {
        when (pairing) {
            is PairingState.Searching, is PairingState.Ready, PairingState.Working -> PairingProgress(pairing, onSubmit, onCancel)
            else -> {
                Text(stringResource(R.string.wizard_intro))
                Step(1, R.string.wizard_step_developer, R.string.wizard_step_developer_text, phone.developerMode) {
                    SettingsScreens.aboutPhone(context)
                }
                Step(2, R.string.wizard_step_wifi, R.string.wizard_step_wifi_text, phone.wifi) { SettingsScreens.wifi(context) }
                Step(3, R.string.wizard_step_wireless, R.string.wizard_step_wireless_text, phone.wirelessDebugging == true) {
                    SettingsScreens.wirelessDebugging(context)
                }
                Step(4, R.string.wizard_step_notifications, R.string.wizard_step_notifications_text, phone.notifications, R.string.wizard_allow) {
                    // После двух отказов Android больше не показывает запрос, остаются настройки.
                    if (asked || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) SettingsScreens.notifications(context)
                    else askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                Text(stringResource(R.string.wizard_consent_title), style = MaterialTheme.typography.titleSmall)
                SwitchRow(stringResource(R.string.consent_restore), stringResource(R.string.consent_restore_text), autoRestore) { autoRestore = it }
                SwitchRow(stringResource(R.string.consent_expiry), stringResource(R.string.consent_expiry_text), keepKey) { keepKey = it }
                Button(
                    onClick = { onStart(autoRestore, keepKey); SettingsScreens.wirelessDebugging(context) },
                    enabled = phone.developerMode && phone.wifi && phone.wirelessDebugging != false,
                    modifier = Modifier.testTag("start_pairing"),
                ) { Text(stringResource(R.string.wizard_start)) }
            }
        }
    }
}

@Composable
private fun Step(number: Int, title: Int, text: Int, done: Boolean, action: Int = R.string.action_open_settings, onAction: () -> Unit) {
    val status = stringResource(if (done) R.string.wizard_step_done else R.string.wizard_step_todo)
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (done) "✓" else "$number",
            style = MaterialTheme.typography.titleMedium,
            color = if (done) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 20.dp).clearAndSetSemantics { contentDescription = status },
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            if (!done) {
                Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                FilledTonalButton(onClick = onAction) { Text(stringResource(action)) }
            }
        }
    }
}

@Composable
private fun PairingProgress(state: PairingState, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var code by rememberSaveable { mutableStateOf("") }
    if (state == PairingState.Working) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(24.dp))
            Text(stringResource(R.string.wizard_working))
        }
        return
    }
    val failure = when (state) {
        is PairingState.Searching -> state.lastFailure
        is PairingState.Ready -> state.lastFailure
        else -> null
    }
    failure?.let { Text(stringResource(it.messageRes), color = MaterialTheme.colorScheme.error) }
    Text(stringResource(if (state is PairingState.Ready) R.string.pairing_ready_text else R.string.wizard_searching))
    Text(stringResource(R.string.wizard_split_screen), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(
        value = code,
        onValueChange = { code = it.take(MAX_CODE_INPUT) },
        label = { Text(stringResource(R.string.pairing_code_label)) },
        enabled = state is PairingState.Ready,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onSubmit(code) }),
        modifier = Modifier.fillMaxWidth().testTag("code"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onSubmit(code) }, enabled = state is PairingState.Ready && code.isNotBlank()) {
            Text(stringResource(R.string.wizard_submit))
        }
        if (state is PairingState.Searching) SettingsButton { SettingsScreens.wirelessDebugging(context) }
        TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
    }
}

@Composable
private fun BindingCard(
    phone: PhoneState,
    status: BindingStatus,
    onAutoRestore: (Boolean) -> Unit,
    onKeepKey: (Boolean) -> Unit,
    onForget: () -> Unit,
) {
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    Section(stringResource(R.string.binding_title)) {
        SwitchRow(stringResource(R.string.consent_restore), stringResource(R.string.consent_restore_text), phone.autoRestore, onChange = onAutoRestore)
        if (phone.autoRestore) {
            StatusLine(
                when {
                    phone.canEnableDebugging -> R.string.binding_restore_ok
                    status.canEnableDebugging == false -> R.string.binding_restore_refused
                    else -> R.string.binding_restore_pending
                },
            )
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) StatusLine(R.string.binding_restore_old_android)
        }
        SwitchRow(stringResource(R.string.consent_expiry), stringResource(R.string.consent_expiry_text), phone.keepKeyForever, onChange = onKeepKey)
        when {
            phone.keepKeyForever && status.keyKeptForever == true -> StatusLine(R.string.binding_expiry_ok)
            phone.keepKeyForever && status.keyKeptForever == false -> StatusLine(R.string.binding_expiry_failed)
            !phone.keepKeyForever && phone.expiryChanged -> StatusLine(R.string.binding_expiry_restore_pending)
        }
        TextButton(onClick = { confirmForget = true }) { Text(stringResource(R.string.binding_forget)) }
    }
    if (confirmForget) {
        ConfirmDialog(
            title = stringResource(R.string.binding_forget_title),
            text = stringResource(R.string.binding_forget_text),
            confirm = stringResource(R.string.binding_forget),
            onConfirm = onForget,
            onDismiss = { confirmForget = false },
        )
    }
}

@Composable
private fun StatusLine(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun TcpCard() {
    Section(stringResource(R.string.tcp_title)) {
        Text(stringResource(R.string.tcp_text))
        SelectionContainer { Text(stringResource(R.string.tcp_command), fontFamily = FontFamily.Monospace) }
        Text(stringResource(R.string.tcp_after))
    }
}

@Composable
private fun MethodsCard(phone: PhoneState, onChoose: (MethodKind?) -> Unit) {
    Section(stringResource(R.string.methods_title)) {
        Column(Modifier.selectableGroup()) {
            MethodRow(stringResource(R.string.methods_auto), null, phone.preferred == null) { onChoose(null) }
            MethodKind.entries.forEach { kind ->
                val note = when (val availability = phone.methods[kind]) {
                    null -> null
                    Availability.Ready -> stringResource(R.string.methods_ready)
                    is Availability.NeedsAction -> stringResource(availability.reason.messageRes)
                    is Availability.Unsupported -> stringResource(availability.reason.messageRes)
                }
                MethodRow(stringResource(kind.labelRes), note, phone.preferred == kind) { onChoose(kind) }
            }
        }
    }
}

@Composable
private fun MethodRow(title: String, note: String?, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** С запасом на пробелы, которые добавляют клавиатуры. */
private const val MAX_CODE_INPUT = 12
