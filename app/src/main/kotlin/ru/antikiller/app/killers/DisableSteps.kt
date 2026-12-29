package ru.antikiller.app.killers

import ru.antikiller.analyzer.killers.KillerSignature
import ru.antikiller.analyzer.killers.KillerSwitch

sealed interface DisableResult {
    data class Changed(val change: PackageChange) : DisableResult

    /** Механизм сам не выключился: переключатель должен выключить владелец на его экране. */
    data class SwitchNeeded(
        val state: SwitchState,
        /** Приложение было отключено, и его пришлось включить, чтобы открылся экран с переключателем. */
        val wasDisabled: Boolean = false,
    ) : DisableResult
}

/** @property isSwitchRestored вернулись ли прежние настройки механизма */
data class EnableResult(val change: PackageChange, val isSwitchRestored: Boolean = true)

/**
 * Отключение и возврат целиком, со всеми шагами по порядку. У обычного приложения шаг один. Если же
 * механизм живёт отдельно от приложения, сначала выключается он: отключённое приложение его не
 * остановит, а переключатель пропадёт вместе с ним.
 */
class DisableSteps(private val packages: PackageControl, private val switches: SwitchControl) {

    /** Состояние до первого изменения. */
    suspend fun original(packageName: String, signature: KillerSignature?, now: Long) =
        Original(packages.state(packageName), signature?.switchOff?.let { switches.backup(it) }, now)

    /**
     * @param isSwitchedOffByOwner владелец говорит, что выключил переключатель сам. Верим ему, только
     * если телефон не утверждает обратного.
     */
    suspend fun disable(
        packageName: String,
        signature: KillerSignature?,
        way: DisableWay,
        consent: DisableConsent,
        isSwitchedOffByOwner: Boolean = false,
    ): DisableResult {
        if (packages.isProtected(packageName)) return DisableResult.Changed(PackageChange.Protected)
        val switch = signature?.switchOff
        if (switch != null) {
            val hasService = switches.hasService(switch)
            var state = switches.state(switch)
            // Спросить некого: остаются настройки и слова владельца.
            if (!hasService && (isSwitchedOffByOwner || switches.isOffInSettings(switch))) state = SwitchState.OFF
            val wasDisabled = packages.state(packageName) != PackageState.ENABLED
            // Отключённое удаляется и так: на механизм это не влияет, а включать его ради догадки незачем.
            if (state == SwitchState.UNKNOWN && wasDisabled && way == DisableWay.REMOVE) state = SwitchState.OFF
            if (state != SwitchState.OFF) {
                // Экран переключателя открывается, только пока приложение включено.
                if (wasDisabled) packages.enable(packageName)
                if (hasService) state = switches.turnOff(switch)
            }
            if (state == SwitchState.UNKNOWN && isSwitchedOffByOwner) state = SwitchState.OFF
            if (state != SwitchState.OFF) return DisableResult.SwitchNeeded(state, wasDisabled)
        }
        return DisableResult.Changed(packages.disable(packageName, way, consent))
    }

    /**
     * Включает или выключает один механизм, приложение остаётся как есть.
     *
     * @return null, если телефон подтвердил новое состояние
     */
    suspend fun setSwitch(packageName: String, switch: KillerSwitch, isOn: Boolean, before: SwitchBackup?): KillerOutcome? {
        if (packages.isProtected(packageName)) return KillerOutcome.Forbidden(packageName)
        val state = if (isOn) switches.turnOn(switch, before) else switches.turnOff(switch)
        if (state == if (isOn) SwitchState.ON else SwitchState.OFF) return null
        val app = packages.state(packageName)
        if (isOn || app == PackageState.ENABLED) return KillerOutcome.SwitchNotTurned(packageName)
        // Экран переключателя открывается, только пока приложение включено.
        packages.enable(packageName)
        return KillerOutcome.SwitchNeeded(packageName, if (app == PackageState.REMOVED) DisableWay.REMOVE else DisableWay.DISABLE, state, wasDisabled = true)
    }

    /** Сначала приложение, потом его механизм. */
    suspend fun enable(packageName: String, signature: KillerSignature?, original: Original?): EnableResult {
        val change = packages.enable(packageName)
        val switch = signature?.switchOff
        if (change !is PackageChange.Done || switch == null || original?.switch == null) return EnableResult(change)
        return EnableResult(change, isSwitchRestored = switches.restore(switch, original.switch))
    }
}
