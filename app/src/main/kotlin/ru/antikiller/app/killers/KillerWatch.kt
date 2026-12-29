package ru.antikiller.app.killers

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import ru.antikiller.app.lists.ListCenter
import ru.antikiller.app.lists.ListOutcome
import ru.antikiller.app.lists.PhoneList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Проверяет после загрузки телефона, не вернулось ли отключённое и не сбросились ли списки исключений,
 * и сообщает уведомлением. Сама ничего не исправляет: это решает владелец.
 */
class KillerWatch(private val context: Context, private val killers: KillerCenter, private val lists: ListCenter) {
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    /** Телефон загрузился, подключения ещё нет. */
    fun onBoot() {
        if (killers.isCheckAwaited()) notify(CHECK_ID, builder(R.string.watch_check_title, context.getString(R.string.watch_check_text)))
        val reset = lists.resetByReboot().filterNot { killers.isSwitchedOff(it.packageName) }
        if (reset.isNotEmpty()) {
            val titles = reset.joinToString { it.title.get(language) }
            notify(LISTS_ID, builder(R.string.watch_lists_check_title, context.getString(R.string.watch_lists_check_text, titles)))
        }
    }

    /** Подключение восстановлено в фоне. */
    suspend fun checkAfterBoot() {
        val hasKillers = killers.hasSomethingToCheck()
        if (!hasKillers && !lists.hasEdits()) return
        val isAwaited = killers.isCheckAwaited()
        if (!check(isAwaited, hasKillers)) return
        // Когда именно прошивка возвращает лимит и составляет свои списки, неизвестно, поэтому смотрим ещё раз.
        delay(SECOND_LOOK)
        check(isAwaited, hasKillers)
    }

    private suspend fun check(isAwaited: Boolean, hasKillers: Boolean): Boolean {
        if (!killers.refresh().await()) return false
        val status = killers.status.value ?: return false
        if (hasKillers) report(status, isAwaited)
        if (lists.hasEdits()) checkLists()
        return true
    }

    private fun report(status: KillerStatus, isAwaited: Boolean) {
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
    }

    private suspend fun checkLists() {
        if (!lists.refresh().await()) return
        // Пока механизм выключен, его список никому не нужен.
        val lost = lost().filterNot { it.isOff }
        if (lost.isEmpty()) return notifications.cancel(LISTS_ID)
        val text = lost.joinToString("\n") { "${title(it)}: ${appNames(it.lost.added + it.lost.removed)}" }
        notify(LISTS_ID, builder(R.string.watch_lists_title, text).addAction(0, context.getString(R.string.list_bring_back), button(WatchButtonReceiver.LISTS)))
    }

    /** Нажата кнопка в уведомлении о списках. */
    suspend fun bringListsBack() {
        notify(LISTS_ID, builder(R.string.watch_lists_working, null).setProgress(0, 0, true))
        if (!lists.refresh().await()) return notify(LISTS_ID, builder(R.string.watch_lists_failed_title, context.getString(R.string.watch_lists_unread)))
        val outcomes = lost().filterNot { it.isOff }.associateWith { lists.bringBack(it.id).await() }
        val failed = outcomes.filterValues { it !is ListOutcome.Saved }.keys
        lists.outcomeShown()
        when {
            // Пока уведомление висело, отметки уже вернули в самом приложении.
            outcomes.isEmpty() -> notifications.cancel(LISTS_ID)
            failed.isNotEmpty() ->
                notify(LISTS_ID, builder(R.string.watch_lists_failed_title, context.getString(R.string.watch_lists_failed, failed.joinToString(transform = ::title))))
            else -> notify(LISTS_ID, builder(R.string.watch_lists_done_title, outcomes.keys.joinToString(transform = ::title)))
        }
    }

    private fun lost(): List<PhoneList> = lists.lists.value.orEmpty().filterNot { it.lost.isEmpty }

    private fun title(list: PhoneList) = list.spec?.title?.get(language).orEmpty()

    private fun appNames(packages: Collection<String>) = packages.joinToString { name ->
        try {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(name, 0)) }
        } catch (_: PackageManager.NameNotFoundException) {
            name
        }
    }

    private fun showLimit(limit: Int) = notify(
        LIMIT_ID,
        builder(R.string.watch_limit_title, context.getString(R.string.watch_limit_text, limit)).addAction(
            0, context.getString(R.string.limit_reset),
            button(WatchButtonReceiver.LIMIT),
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

    private fun button(action: String) =
        PendingIntent.getBroadcast(context, 0, Intent(action, null, context, WatchButtonReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)

    private suspend fun resetOutcome(timeout: Duration) = withTimeoutOrNull(timeout) { killers.outcome.filterNotNull().first() }

    private val language get() = context.getString(R.string.content_language)

    private fun names(packages: Collection<String>) = packages.joinToString { name ->
        killers.base.find(name)?.name?.get(language) ?: name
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
        const val LISTS_ID = 5
        val SECOND_LOOK = 2.minutes
        val RESET_TIMEOUT = 25.seconds
        val LATE_ANSWER = 2.minutes
    }
}

/** Кнопки в уведомлениях. Снаружи приёмник недоступен. */
class WatchButtonReceiver : BroadcastReceiver() {
    companion object {
        const val LIMIT = "limit"
        const val LISTS = "lists"
        private val RESTORE_TIMEOUT = 25.seconds

        /** Через минуту система сочла бы приёмник зависшим. */
        private val RECEIVER_TIME = 50.seconds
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
                if (intent.action == LISTS) graph.killerWatch.bringListsBack() else graph.killerWatch.resetLimit()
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
