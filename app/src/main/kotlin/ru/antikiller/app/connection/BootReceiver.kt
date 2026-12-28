package ru.antikiller.app.connection

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.app.graph

/**
 * После загрузки телефона напоминает проверить отключённое, ждёт Wi-Fi и восстанавливает подключение,
 * если это разрешено в мастере.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        context.graph.killerWatch.onBoot()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !context.graph.connection.mayRestore()) return
        RestoreJobService.schedule(context)
        context.graph.journal.event(JournalEvent.RESTORE_SCHEDULED)
    }
}

/**
 * Задание, а не ожидание в приёмнике: сразу после загрузки Wi-Fi обычно ещё нет, а система сама
 * запустит задание, когда он появится.
 */
class RestoreJobService : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = graph.scope.launch {
            try {
                graph.connection.restoreInBackground()
                graph.killerWatch.checkAfterBoot()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    /** Wi-Fi пропал посередине: система запустит задание ещё раз, когда он вернётся. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        private const val JOB_ID = 1

        @RequiresApi(Build.VERSION_CODES.P)
        fun schedule(context: Context) {
            val wifi = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                // Интернет не нужен: подключение идёт к самому телефону.
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, RestoreJobService::class.java))
                .setRequiredNetwork(wifi)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }
    }
}
