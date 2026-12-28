package ru.antikiller.analyzer.vm

import ru.antikiller.analyzer.Device
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.Signal
import ru.antikiller.analyzer.apk.ComponentKind
import ru.antikiller.analyzer.codes.CodeIntent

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

    /** Намерение каждого запуска. null: известно не полностью или запусков с разным содержимым несколько. */
    val intents = HashMap<Launch, CodeIntent?>()
    val signals = LinkedHashSet<Signal>()
    val messages = LinkedHashSet<Localized>()

    /** Классы приложения, отданные системе: кнопки окон, фоновые задачи. */
    val callbacks = LinkedHashSet<String>()

    /** Программа записала что-то в свои данные: повторить её действие одним запуском уже нельзя. */
    var savesData = false
        private set

    /** Всё, что делает сам открытый экран, когда программа передаёт ему код. Запусти этот экран, и оно повторится. */
    private val byScreen = HashSet<Any>()
    private var isInsideScreen = false

    /** Набранный код ушёл туда, где проследить его нельзя. */
    var isOpaque = false

    /** Прогон остановлен по пределу шагов или вложенности. */
    var isStopped = false
    var steps = 0

    fun insideScreen(action: () -> Unit) {
        if (isInsideScreen) return action()
        val before = effects()
        isInsideScreen = true
        try {
            action()
        } finally {
            isInsideScreen = false
            byScreen.addAll(effects() - before)
        }
    }

    fun savesData() {
        if (!isInsideScreen) savesData = true
    }

    /** Действия самой программы, без открытого ею экрана. */
    fun ownEffects(): Set<Any> = effects() - byScreen

    fun effects(): Set<Any> = launches + signals + messages + callbacks

    fun launched(launch: Launch, intent: CodeIntent?) {
        intents[launch] = if (launches.add(launch) || intents[launch] == intent) intent else null
    }
}
