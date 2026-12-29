package ru.antikiller.app.killers

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.app.MainActivity
import ru.antikiller.app.R
import ru.antikiller.app.graph
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Проверяет после загрузки телефона, не вернулось ли отключённое, и сообщает уведомлением. Сама
 * ничего не исправляет: это решает владелец.
 */
class KillerWatch(private val context: Context, private val killers: KillerCenter) {
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    /** Телефон загрузился, подключения ещё нет. */
    fun onBoot() {
        if (killers.isCheckAwaited()) notify(CHECK_ID, builder(R.string.watch_check_title, context.getString(R.string.watch_check_text)))
    }

    /** Подключение восстановлено в фоне. */
    suspend fun checkAfterBoot() {
        if (!killers.hasSomethingToCheck()) return
        val isAwaited = killers.isCheckAwaited()
        if (!check(isAwaited)) return
        // Когда именно прошивка возвращает лимит, неизвестно, поэтому смотрим ещё раз.
        delay(SECOND_LOOK)
        check(isAwaited)
    }

    private suspend fun check(isAwaited: Boolean): Boolean {
        if (!killers.refresh().await()) return false
        val status = killers.status.value ?: return false
        val lines = buildList {
            if (status.isFirmwareNew) add(context.getString(R.string.watch_firmware))
            if (status.cameBack.isNotEmpty()) add(context.getString(R.string.watch_came_back, names(status.cameBack)))
            if (status.switchedBack.isNotEmpty()) add(context.getString(R.string.watch_switched_back, names(status.switchedBack)))
            if (status.stillWorking.isNotEmpty()) add(context.getString(R.string.watch_still_works, names(status.stillWorking)))
            if (status.idle.isNotEmpty()) add(context.getString(R.string.killers_idle, names(status.idle)))
            if (status.unread.isNotEmpty()) add(context.getString(R.string.killers_unread, names(status.unread)))
            if (status.isAllOff) add(context.getString(R.string.watch_good_text))
        }
        val hasProblem = status.cameBack.isNotEmpty() || status.stillWorking.isNotEmpty() || status.switchedBack.isNotEmpty()
        when {
            hasProblem -> notify(CHECK_ID, builder(R.string.watch_problem_title, lines.joinToString("\n")))
            isAwaited || status.isFirmwareNew ->
                notify(CHECK_ID, builder(R.string.watch_good_title, lines.joinToString("\n")))
        }
        if (killers.isLimitBack(status)) showLimit(status.limit!!.current)
        return true
    }

    private fun showLimit(limit: Int) = notify(
        LIMIT_ID,
        builder(R.string.watch_limit_title, context.getString(R.string.watch_limit_text, limit)).addAction(
            0, context.getString(R.string.limit_reset),
            PendingIntent.getBroadcast(context, 0, Intent(context, ResetLimitReceiver::class.java), PendingIntent.FLAG_IMMUTABLE),
        ),
    )

    /** Нажата кнопка в уведомлении о лимите. */
    suspend fun resetLimit() {
        notify(LIMIT_ID, builder(R.string.watch_limit_resetting, null).setProgress(0, 0, true))
        killers.resetLimit()
        val outcome = resetOutcome(RESET_TIMEOUT) ?: run {
            // Ответа ещё нет, но лимит мог и сняться: говорить о неудаче рано.
            notify(LIMIT_ID, builder(R.string.watch_limit_unknown_title, context.getString(R.string.watch_limit_unknown)))
            resetOutcome(LATE_ANSWER) ?: return
        }
        when (outcome) {
            is KillerOutcome.LimitGone -> {
                killers.outcomeShown()
                notify(LIMIT_ID, builder(R.string.limit_gone_title, context.getString(R.string.limit_gone, outcome.limit.current)))
            }
            // Причину и запасной способ покажет экран.
            else -> notify(LIMIT_ID, builder(R.string.limit_stays_title, context.getString(R.string.watch_limit_failed)))
        }
    }

    private suspend fun resetOutcome(timeout: Duration) = withTimeoutOrNull(timeout) { killers.outcome.filterNotNull().first() }

    private fun names(packages: Collection<String>) = packages.joinToString { name ->
        killers.base.find(name)?.name?.get(context.getString(R.string.content_language)) ?: name
    }

    private fun builder(title: Int, text: String?) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(title))
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(context, 1, MainActivity.killers(context), PendingIntent.FLAG_IMMUTABLE))

    @SuppressLint("MissingPermission") // Без разрешения уведомления нет, а то же самое видно на экране.
    private fun notify(id: Int, builder: NotificationCompat.Builder) {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.watch_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        notifications.notify(id, builder.build())
    }

    private companion object {
        const val CHANNEL = "killers"
        const val CHECK_ID = 3
        const val LIMIT_ID = 4
        val SECOND_LOOK = 2.minutes
        val RESET_TIMEOUT = 25.seconds
        val LATE_ANSWER = 2.minutes
    }
}

/** Кнопка «Сбросить лимит» в уведомлении. Снаружи приёмник недоступен. */
class ResetLimitReceiver : BroadcastReceiver() {
    private companion object {
        val RESTORE_TIMEOUT = 25.seconds

        /** Через минуту система сочла бы приёмник зависшим. */
        val RECEIVER_TIME = 50.seconds
    }

    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val graph = context.graph
        graph.scope.launch {
            val work = launch {
                // Приложение могли выгрузить из памяти вместе с подключением.
                if (graph.connection.manager.state.value !is ConnectionState.Connected) {
                    withTimeoutOrNull(RESTORE_TIMEOUT) { graph.connection.restoreInBackground() }
                }
                graph.killerWatch.resetLimit()
            }
            // Опоздавший ответ дождётся сама работа, а приёмник обязан закончить вовремя.
            try {
                withTimeoutOrNull(RECEIVER_TIME) { work.join() }
            } finally {
                result.finish()
            }
        }
    }
}
