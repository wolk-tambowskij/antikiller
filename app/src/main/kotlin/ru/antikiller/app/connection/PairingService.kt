/*
 * Идея вводить код в ответе на уведомление взята из Shizuku (RikkaApps/Shizuku,
 * AdbPairingService.kt), Apache License 2.0. Текст лицензии: licenses/Apache-2.0.txt.
 */
package ru.antikiller.app.connection

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.connect.PairingState
import ru.antikiller.app.MainActivity
import ru.antikiller.app.R
import ru.antikiller.app.graph
import ru.antikiller.app.ui.label
import ru.antikiller.app.ui.message

/**
 * Держит поиск порта, пока владелец в настройках. Окно с кодом закрывается, если из них уйти,
 * поэтому код вводится в ответе на уведомление.
 */
class PairingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pairing get() = graph.connection.pairing
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.pairing_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                setShowBadge(false)
            },
        )
        pairing.start()
        startInForeground()
        scope.launch { pairing.state.collect(::show) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString().orEmpty()
                scope.launch {
                    // Система могла перезапустить службу между показом уведомления и ответом:
                    // тогда порт сначала нужно найти снова.
                    pairing.state.first { it is PairingState.Ready || it is PairingState.Paired }
                    pairing.submit(code)
                }
            }
            ACTION_STOP -> finish()
        }
        return START_NOT_STICKY
    }

    /** Android 14 и новее даёт такой службе около трёх минут. */
    override fun onTimeout(startId: Int) {
        finish(getString(R.string.pairing_timeout_title), getString(R.string.pairing_timeout_text))
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(state: PairingState) {
        when (state) {
            PairingState.Idle -> finish()
            is PairingState.Paired -> finish(
                getString(R.string.pairing_done_title),
                when (val connection = state.connection) {
                    is ConnectionState.Connected -> getString(R.string.pairing_done_connected, connection.kind.label(this))
                    is ConnectionState.Failed -> connection.failure.message(this)
                    else -> null
                },
            )
            else -> notify(ONGOING_ID, ongoing(state))
        }
    }

    private fun startInForeground() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
        try {
            ServiceCompat.startForeground(this, ONGOING_ID, ongoing(pairing.state.value), type)
        } catch (e: IllegalStateException) {
            // Служба стала бы обычной фоновой. Поле ввода в приложении при этом работает.
            Log.w(TAG, "foreground start refused", e)
        }
    }

    /** Завершает службу, при желании оставив обычное уведомление с итогом. */
    private fun finish(title: String? = null, text: String? = null) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (title != null) {
            notify(
                RESULT_ID,
                builder(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).build(),
            )
        }
        val state = pairing.state.value
        if (state !is PairingState.Paired && state !is PairingState.Idle) pairing.stop()
        stopSelf()
    }

    private fun ongoing(state: PairingState): Notification = when (state) {
        is PairingState.Ready -> builder(getString(R.string.pairing_ready_title))
            .setContentText(state.lastFailure?.message(this) ?: getString(R.string.pairing_ready_text))
            .addAction(replyAction())
        PairingState.Working -> builder(getString(R.string.pairing_working_title)).setProgress(0, 0, true)
        else -> builder(getString(R.string.pairing_searching_title))
            .setContentText((state as? PairingState.Searching)?.lastFailure?.message(this) ?: getString(R.string.pairing_searching_text))
            .addAction(0, getString(R.string.action_cancel), serviceIntent(ACTION_STOP, PendingIntent.FLAG_IMMUTABLE))
    }.setOngoing(true).build()

    private fun builder(title: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setOnlyAlertOnce(false)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )

    private fun replyAction() = NotificationCompat.Action.Builder(
        0,
        getString(R.string.pairing_enter_code),
        // Система дописывает введённый код в этот Intent, поэтому он изменяемый; компонент задан явно.
        serviceIntent(ACTION_REPLY, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0),
    ).addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel(getString(R.string.pairing_code_label)).build()).build()

    private fun serviceIntent(action: String, flags: Int): PendingIntent = PendingIntent.getForegroundService(
        this,
        action.hashCode(),
        Intent(this, PairingService::class.java).setAction(action),
        flags or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @SuppressLint("MissingPermission") // Без разрешения уведомление просто не появится, код вводится в приложении.
    private fun notify(id: Int, notification: Notification) = notifications.notify(id, notification)

    companion object {
        private const val TAG = "AntiKiller/pairing"
        private const val CHANNEL = "pairing"
        private const val ONGOING_ID = 1
        private const val RESULT_ID = 2
        private const val KEY_CODE = "code"
        private const val ACTION_REPLY = "ru.antikiller.app.PAIRING_REPLY"
        private const val ACTION_STOP = "ru.antikiller.app.PAIRING_STOP"

        /** Вызывать только из открытого приложения. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, PairingService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PairingService::class.java))
        }
    }
}
