package ru.antikiller.app.ui

import android.content.Context
import android.content.pm.PackageManager
import android.text.format.DateUtils
import androidx.annotation.StringRes
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.killers.DisableLevel
import ru.antikiller.analyzer.killers.KillCall
import ru.antikiller.analyzer.killers.KillCode
import ru.antikiller.analyzer.killers.KillTrigger
import ru.antikiller.app.R
import ru.antikiller.app.killers.Basis
import ru.antikiller.app.killers.CheckVerdict
import ru.antikiller.app.killers.KillSummary
import ru.antikiller.app.killers.KillerEntry
import ru.antikiller.app.killers.KillerStatus
import ru.antikiller.app.killers.PackageCheck
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.SwitchState

/** Слова о киллерах: из базы, а о незнакомых приложениях то, что видно в их коде и в журнале. */
internal class KillerTexts(private val context: Context) {
    private val language = context.getString(R.string.content_language)
    private val packages = context.packageManager
    private val names = HashMap<String, String>()

    /** Отключённые и удалённые приложения тоже имеют название. */
    fun appName(packageName: String): String = names.getOrPut(packageName) {
        try {
            packages.getApplicationLabel(packages.getApplicationInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    /** Есть ли приложение на телефоне; отключённое тоже считается. */
    fun isInstalled(packageName: String): Boolean = try {
        packages.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun local(text: Localized): String = text.get(language)

    fun name(entry: KillerEntry) = entry.signature?.name?.get(language) ?: appName(entry.packageName)

    fun does(entry: KillerEntry): String = entry.signature?.does?.get(language)
        ?: entry.code?.let(::inCode)
        ?: context.getString(if (entry.kills != null) R.string.killer_only_log else R.string.killer_only_owner)

    /** Что останавливает и по какому поводу. */
    fun inCode(code: KillCode): String {
        val what = code.calls.map { context.getString(it.textRes) }.distinct().joinToString()
        val whenever = code.triggers.map { context.getString(it.textRes) }.distinct().joinToString()
        return context.getString(R.string.killer_code, what, whenever)
    }

    fun basis(entry: KillerEntry): String =
        context.getString(R.string.killer_basis, entry.basis.joinToString { context.getString(it.textRes) })

    fun kills(summary: KillSummary): String = context.getString(
        R.string.killer_kills,
        summary.count,
        DateUtils.formatDateTime(context, summary.lastMillis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH),
        summary.victims.take(MAX_VICTIMS).joinToString { (name, count) -> "${appName(name)} ($count)" },
    )

    /** Что пропадёт после отключения. */
    fun loss(entry: KillerEntry): String = when {
        entry.signature == null -> context.getString(R.string.killer_loss_unknown)
        else -> entry.signature.loss?.get(language) ?: context.getString(R.string.killer_loss_nothing)
    }

    /** @param isSwitchShown состояние механизма уже видно на переключателе */
    fun check(check: PackageCheck, isSwitchShown: Boolean): List<String> = listOfNotNull(
        process(check.pids),
        context.getString(if (check.services.isEmpty()) R.string.check_no_service else R.string.check_service),
        check.switch?.takeIf { !isSwitchShown }?.let {
            context.getString(
                when (it) {
                    SwitchState.ON -> R.string.check_switch_on
                    SwitchState.OFF -> R.string.check_switch_off
                    SwitchState.UNKNOWN -> R.string.check_switch_unknown
                },
            )
        },
        context.getString(R.string.check_kills, check.killsSinceBoot),
    )

    fun process(pids: List<Int>): String =
        if (pids.isEmpty()) context.getString(R.string.check_no_process) else context.getString(R.string.check_process, pids.joinToString())

    /** Что из отключённого вернулось или продолжает работать; `null`: ничего. */
    fun problem(status: KillerStatus, names: Map<String, String>): String? = listOfNotNull(
        list(R.string.watch_came_back, status.cameBack, names),
        list(R.string.watch_switched_back, status.switchedBack, names),
        list(R.string.watch_still_works, status.stillWorking, names),
    ).joinToString("\n").ifEmpty { null }

    fun idle(status: KillerStatus, names: Map<String, String>): String? = list(R.string.killers_idle, status.idle, names)

    private fun list(text: Int, packages: List<String>, names: Map<String, String>) =
        if (packages.isEmpty()) null else context.getString(text, packages.joinToString { names[it] ?: it })

    private companion object {
        const val MAX_VICTIMS = 5
    }
}

@get:StringRes
internal val KillCall.textRes: Int
    get() = when (this) {
        KillCall.FORCE_STOP -> R.string.call_force_stop
        KillCall.KILL_PIDS -> R.string.call_kill_pids
        KillCall.KILL_BACKGROUND -> R.string.call_kill_background
        KillCall.REMOVE_TASK -> R.string.call_remove_task
        KillCall.PROCESS_LIMIT -> R.string.call_process_limit
    }

@get:StringRes
internal val KillTrigger.textRes: Int
    get() = when (this) {
        KillTrigger.SCREEN_OFF -> R.string.trigger_screen_off
        KillTrigger.IDLE -> R.string.trigger_idle
        KillTrigger.ALARM -> R.string.trigger_alarm
        KillTrigger.JOB -> R.string.trigger_job
    }

@get:StringRes
internal val Basis.textRes: Int
    get() = when (this) {
        Basis.KNOWN -> R.string.basis_known
        Basis.CODE -> R.string.basis_code
        Basis.LOG -> R.string.basis_log
        Basis.OWNER -> R.string.basis_owner
    }

@get:StringRes
internal val PackageState.labelRes: Int
    get() = when (this) {
        PackageState.ENABLED -> R.string.state_enabled
        PackageState.DISABLED -> R.string.state_disabled
        PackageState.REMOVED -> R.string.state_removed
        PackageState.MISSING -> R.string.state_missing
    }

@get:StringRes
internal val DisableLevel.labelRes: Int
    get() = when (this) {
        DisableLevel.RECOMMENDED -> R.string.level_recommended
        DisableLevel.CAREFUL -> R.string.level_careful
        DisableLevel.KEEP -> R.string.level_keep
    }

@get:StringRes
internal val CheckVerdict.textRes: Int
    get() = when (this) {
        CheckVerdict.OFF -> R.string.verdict_off
        CheckVerdict.IDLE_PROCESS -> R.string.verdict_idle
        CheckVerdict.STILL_WORKS -> R.string.verdict_still_works
        CheckVerdict.SWITCH_IS_ON -> R.string.verdict_switch_on
        CheckVerdict.SWITCH_UNKNOWN -> R.string.verdict_switch_unknown
        CheckVerdict.CAME_BACK -> R.string.verdict_came_back
        CheckVerdict.REBOOT_NEEDED -> R.string.verdict_reboot
    }
