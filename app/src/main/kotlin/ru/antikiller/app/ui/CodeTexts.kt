package ru.antikiller.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import ru.antikiller.analyzer.Condition
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.SignalKind
import ru.antikiller.analyzer.apk.ComponentKind
import ru.antikiller.analyzer.codes.CodeEntry
import ru.antikiller.analyzer.codes.CodeSource
import ru.antikiller.analyzer.codes.CodeState
import ru.antikiller.analyzer.codes.CodeTarget
import ru.antikiller.analyzer.codes.PackageProblem
import ru.antikiller.analyzer.codes.ProblemKind
import ru.antikiller.analyzer.codes.Purpose
import ru.antikiller.app.R
import ru.antikiller.app.codes.RunOutcome

/** Слова о кодах: из словаря, а если записи нет, то из того, что видно в программе. */
internal class CodeTexts(private val context: Context) {

    private val language = context.getString(R.string.content_language)
    private val packages = context.packageManager

    fun appName(packageName: String): String = try {
        packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    fun name(entry: CodeEntry): String {
        entry.known?.let { return it.name.get(language) }
        val purpose = Purpose.of(entry.found)
        return purpose.title?.get(language)
            ?: purpose.targets.firstNotNullOfOrNull { if (it.isOwn) className(it) else screenOf(it) }
            ?: context.getString(R.string.code_unknown)
    }

    fun description(entry: CodeEntry): String {
        entry.known?.let { return it.description.get(language) }
        val purpose = Purpose.of(entry.found)
        if (purpose.isUnknown) return unknown(entry)
        val actions = purpose.targets.take(MAX_LINES).map(::action)
        val messages = purpose.messages.take(MAX_LINES).map { context.getString(R.string.code_shows_message, it.get(language)) }
        return (actions + messages).distinct().joinToString(" ")
    }

    /** Что делает код, не видно, но имя класса часто говорит само: `DisableChargeHostHandle`. */
    private fun unknown(entry: CodeEntry): String {
        val source = sourceClass(entry)?.substringAfterLast('.') ?: return context.getString(R.string.code_unknown_text)
        return context.getString(R.string.code_unknown_source, source)
    }

    /** Где код найден. null: код стандартный, и на этом телефоне он нигде не найден. */
    fun source(entry: CodeEntry): String? {
        if (entry.found.source == CodeSource.STANDARD) return null
        return context.getString(R.string.code_source, sourceClass(entry) ?: entry.found.packageName)
    }

    private fun sourceClass(entry: CodeEntry) = entry.found.handler ?: entry.found.receiver

    /** Что вышло из выполнения кода. null: ещё неизвестно. */
    fun outcome(outcome: RunOutcome): String? = when (outcome) {
        RunOutcome.InProgress -> null
        RunOutcome.NotPassed -> context.getString(R.string.codes_phone_failed)
        RunOutcome.Unchecked -> context.getString(R.string.run_unchecked)
        RunOutcome.NoNewScreen -> context.getString(R.string.run_no_screen)
        is RunOutcome.Opened -> opened(R.string.run_opened, outcome.packageName, outcome.className)
        is RunOutcome.OpenedDirectly -> opened(R.string.run_opened_directly, outcome.packageName, outcome.className)
    }

    private fun opened(@StringRes text: Int, packageName: String, className: String): String {
        val target = CodeTarget(ComponentKind.ACTIVITY, packageName, className, null, null, isOwn = false)
        val screen = screenOf(target) ?: className(target) ?: packageName
        return "${context.getString(text, screen)} ${context.getString(R.string.code_in_app, appName(packageName))}"
    }

    private fun action(target: CodeTarget): String {
        val name = target.title?.get(language) ?: screenOf(target) ?: className(target) ?: target.action ?: target.packageName.orEmpty()
        val text = when (target.kind) {
            ComponentKind.ACTIVITY -> R.string.code_opens_screen
            ComponentKind.SERVICE -> R.string.code_starts_service
            else -> R.string.code_sends_event
        }
        val action = context.getString(text, name)
        val other = target.packageName?.takeIf { !target.isOwn } ?: return action
        return "$action ${context.getString(R.string.code_in_app, appName(other))}"
    }

    /** Название экрана другого приложения знает система. */
    private fun screenOf(target: CodeTarget): String? {
        val packageName = target.packageName?.takeIf { !target.isOwn && target.kind == ComponentKind.ACTIVITY } ?: return null
        return try {
            target.className?.let { packages.getActivityInfo(ComponentName(packageName, it), 0).loadLabel(packages).toString() }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    /** Имя класса, если его не сократил обфускатор. */
    private fun className(target: CodeTarget) = target.className?.substringAfterLast('.')?.takeIf { it.length > 2 }

    /** Почему код может не сработать. null: препятствий не видно. */
    fun state(entry: CodeEntry): String? {
        if (entry.mayBeUnsupported) return context.getString(R.string.code_may_be_unsupported)
        val conditions = entry.found.conditions.map(::condition).ifEmpty { null }?.joinToString("; ")
        val title = when (entry.found.state) {
            CodeState.ACTIVE -> return null
            CodeState.CONDITION_UNVERIFIED -> R.string.code_state_unverified
            CodeState.TARGET_UNAVAILABLE -> R.string.code_state_unavailable
            CodeState.OTHER_VARIANT -> R.string.code_state_other
        }.let(context::getString)
        return if (conditions == null) "$title." else "$title: $conditions."
    }

    private fun condition(condition: Condition): String {
        val fact = condition.fact
        val required = condition.required
        if (fact is DeviceFact.Installed) {
            return context.getString(if (required == "true") R.string.condition_not_installed else R.string.condition_installed, fact.packageName)
        }
        val name = when (fact) {
            is DeviceFact.Build -> "Build.${fact.field}"
            is DeviceFact.Property -> fact.name
            is DeviceFact.Installed -> fact.packageName
        }
        return when {
            !condition.isReadable -> context.getString(R.string.condition_hidden, name)
            required == null -> context.getString(R.string.condition_differs, name, condition.actual.orEmpty())
            else -> context.getString(R.string.condition_needs, name, required, condition.actual ?: context.getString(R.string.condition_not_set))
        }
    }

    /** Что показать до передачи рискованного кода: что случится, можно ли это отменить и откуда вывод. */
    fun warning(entry: CodeEntry): List<String> = buildList {
        val known = entry.known
        known?.warning?.let { add(it.get(language)) }
        // Запись словаря проверена для другой версии, а разбор этой говорит о большем риске.
        if (known?.warning == null || known.risk < entry.risk) add(context.getString(entry.risk.warningRes))
        val signs = entry.found.signals.filter { it.hops <= MAX_HOPS }.map { context.getString(it.kind.labelRes) }.distinct()
        if (signs.isNotEmpty()) add(context.getString(R.string.warning_signs, signs.joinToString(", ")))
        if (known?.versionCode != null && known.versionCode != entry.found.versionCode) {
            add(context.getString(R.string.warning_other_version))
        }
    }

    fun problem(problem: PackageProblem): String = when (problem.kind) {
        ProblemKind.UNREADABLE -> context.getString(R.string.problem_unreadable)
        ProblemKind.NO_CODE -> context.getString(R.string.problem_no_code)
        ProblemKind.INCOMPLETE -> context.getString(R.string.problem_incomplete, problem.detail.substringAfterLast('.'))
        ProblemKind.TOO_LARGE -> context.getString(R.string.problem_too_large)
    }

    private companion object {
        const val MAX_LINES = 3
        const val MAX_HOPS = 2
    }
}

@get:StringRes
internal val Risk.labelRes: Int
    get() = when (this) {
        Risk.VIEW -> R.string.risk_view
        Risk.UNVERIFIED -> R.string.risk_unverified
        Risk.CHANGES_SETTINGS -> R.string.risk_settings
        Risk.DANGER -> R.string.risk_danger
    }

@get:StringRes
private val Risk.warningRes: Int
    get() = when (this) {
        Risk.VIEW, Risk.UNVERIFIED -> R.string.warning_unverified
        Risk.CHANGES_SETTINGS -> R.string.warning_settings
        Risk.DANGER -> R.string.warning_danger
    }

@get:StringRes
private val SignalKind.labelRes: Int
    get() = when (this) {
        SignalKind.FACTORY_RESET -> R.string.signal_factory_reset
        SignalKind.DATA_WIPE -> R.string.signal_data_wipe
        SignalKind.NVRAM_WRITE -> R.string.signal_nvram
        SignalKind.PROPERTY_SET -> R.string.signal_property
        SignalKind.SETTING_PUT -> R.string.signal_setting
        SignalKind.SYSTEM_FILE_WRITE -> R.string.signal_system_file
        SignalKind.REBOOT -> R.string.signal_reboot
        SignalKind.CHARGING -> R.string.signal_charging
        SignalKind.RADIO -> R.string.signal_radio
        SignalKind.COMPONENT_STATE -> R.string.signal_component
        SignalKind.SHELL_COMMAND -> R.string.signal_shell
        SignalKind.NATIVE_CODE -> R.string.signal_native
        SignalKind.HIDDEN_CALL -> R.string.signal_hidden
    }
