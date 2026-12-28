package ru.antikiller.analyzer.vm

import ru.antikiller.analyzer.Device
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.Signal
import ru.antikiller.analyzer.apk.ComponentKind

/** Условия одного прогона: настоящий телефон с поправками. */
internal data class World(
    /** Значения, которые в этом прогоне отличаются от настоящих. */
    val facts: Map<DeviceFact, String> = emptyMap(),
    /** Исход условий, которые вычислить не удалось: место в коде и истинность. */
    val branches: Map<String, Boolean> = emptyMap(),
) {
    fun value(device: Device, fact: DeviceFact): String? = facts[fact] ?: device.value(fact)

    operator fun plus(choice: Choice): World = when (choice) {
        is Choice.OfFact -> copy(facts = facts + (choice.fact to choice.flip))
        is Choice.OfBranch -> copy(branches = branches + (choice.site to !choice.outcome))
    }
}

/** Развилка, пройденная в прогоне. По ней строится следующий прогон, где исход другой. */
internal sealed interface Choice {
    val site: String
    val outcome: Boolean

    data class OfFact(
        override val site: String,
        override val outcome: Boolean,
        val fact: DeviceFact,
        /** Значение, при котором исход будет противоположным. */
        val flip: String,
    ) : Choice

    data class OfBranch(override val site: String, override val outcome: Boolean) : Choice
}

/** Что программа открывает или рассылает. */
internal data class Launch(
    val kind: ComponentKind,
    val packageName: String?,
    val className: String?,
    val action: String?,
)

internal class Trace {
    /** Коды, с которыми программа сравнила набранный, и класс, где это произошло. */
    val compared = LinkedHashMap<String, String?>()
    val choices = ArrayList<Choice>()
    val launches = LinkedHashSet<Launch>()
    val signals = LinkedHashSet<Signal>()
    val messages = LinkedHashSet<Localized>()

    /** Классы приложения, отданные системе: кнопки окон, фоновые задачи. */
    val callbacks = LinkedHashSet<String>()

    /** Набранный код ушёл туда, где проследить его нельзя. */
    var isOpaque = false

    /** Прогон остановлен по пределу шагов или вложенности. */
    var isStopped = false
    var steps = 0
}
