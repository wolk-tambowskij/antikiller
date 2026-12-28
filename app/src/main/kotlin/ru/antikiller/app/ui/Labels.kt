package ru.antikiller.app.ui

import android.content.Context
import androidx.annotation.StringRes
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.adb.kadb.PairingFailure
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.app.R

/** Слова для кодов из модуля `:adb`. Сам модуль текста для владельца не содержит. */

fun MethodKind.label(context: Context): String = context.getString(labelRes)

@get:StringRes
val MethodKind.labelRes: Int
    get() = when (this) {
        MethodKind.WIRELESS_DEBUGGING -> R.string.method_wireless
        MethodKind.ADB_TCP -> R.string.method_tcp
        MethodKind.SHIZUKU -> R.string.method_shizuku
        MethodKind.ROOT -> R.string.method_root
    }

fun ConnectFailure.message(context: Context): String = context.getString(messageRes)

@get:StringRes
val ConnectFailure.messageRes: Int
    get() = when (this) {
        ConnectFailure.NOT_CONNECTED -> R.string.failure_not_connected
        ConnectFailure.UNSUPPORTED_ANDROID -> R.string.failure_unsupported_android
        ConnectFailure.NOT_PAIRED -> R.string.failure_not_paired
        ConnectFailure.PAIRING_REVOKED -> R.string.failure_pairing_revoked
        ConnectFailure.KEY_DAMAGED -> R.string.failure_key_damaged
        ConnectFailure.NO_WIFI -> R.string.failure_no_wifi
        ConnectFailure.WIRELESS_DEBUGGING_OFF -> R.string.failure_wireless_off
        ConnectFailure.NETWORK_NOT_TRUSTED -> R.string.failure_network_not_trusted
        ConnectFailure.PORT_NOT_FOUND -> R.string.failure_port_not_found
        ConnectFailure.PORT_CLOSED -> R.string.failure_port_closed
        ConnectFailure.AUTH_NOT_CONFIRMED -> R.string.failure_auth_not_confirmed
        ConnectFailure.SHIZUKU_NOT_INSTALLED -> R.string.failure_shizuku_not_installed
        ConnectFailure.SHIZUKU_NOT_RUNNING -> R.string.failure_shizuku_not_running
        ConnectFailure.SHIZUKU_NO_PERMISSION -> R.string.failure_shizuku_no_permission
        ConnectFailure.ROOT_NOT_FOUND -> R.string.failure_root_not_found
        ConnectFailure.ROOT_DENIED -> R.string.failure_root_denied
        ConnectFailure.WRONG_UID -> R.string.failure_wrong_uid
        ConnectFailure.OTHER -> R.string.failure_other
    }

fun PairingFailure.message(context: Context): String = context.getString(messageRes)

@get:StringRes
val PairingFailure.messageRes: Int
    get() = when (this) {
        PairingFailure.BAD_CODE_FORMAT -> R.string.pairing_failure_format
        PairingFailure.PORT_CLOSED -> R.string.pairing_failure_port
        PairingFailure.WRONG_CODE_OR_EXPIRED -> R.string.pairing_failure_code
        PairingFailure.KEY_STORE -> R.string.pairing_failure_key
        PairingFailure.TIMED_OUT -> R.string.pairing_failure_timeout
    }

@get:StringRes
val JournalEvent.labelRes: Int
    get() = when (this) {
        JournalEvent.CONNECT_STARTED -> R.string.event_connect_started
        JournalEvent.CONNECTED -> R.string.event_connected
        JournalEvent.CONNECT_FAILED -> R.string.event_connect_failed
        JournalEvent.DISCONNECTED_BY_OWNER -> R.string.event_disconnected
        JournalEvent.PAIRING_PORT_FOUND -> R.string.event_pairing_port
        JournalEvent.PAIRED -> R.string.event_paired
        JournalEvent.PAIRING_FAILED -> R.string.event_pairing_failed
        JournalEvent.CONNECT_PORT_FOUND -> R.string.event_connect_port
        JournalEvent.WIRELESS_DEBUGGING_ENABLED -> R.string.event_wireless_enabled
        JournalEvent.RESTORE_SCHEDULED -> R.string.event_restore_scheduled
        JournalEvent.RESTORE_STARTED -> R.string.event_restore_started
    }
