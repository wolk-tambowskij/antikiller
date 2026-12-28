package ru.antikiller.analyzer.codes

import ru.antikiller.analyzer.Condition
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.Signal
import ru.antikiller.analyzer.apk.ComponentKind
import ru.antikiller.analyzer.vm.Budget
import ru.antikiller.analyzer.vm.Choice
import ru.antikiller.analyzer.vm.Launch
import ru.antikiller.analyzer.vm.Machine
import ru.antikiller.analyzer.vm.Program
import ru.antikiller.analyzer.vm.Trace
import ru.antikiller.analyzer.vm.World

/** Код, найденный исполнением приёмника, и всё, что он делает. */
internal data class Behaviour(
    val state: CodeState,
    val conditions: List<Condition>,
    val launches: Set<Launch>,
    val signals: Set<Signal>,
    val callbacks: Set<String>,
    val messages: Set<Localized>,
    val isPartial: Boolean,
    /** Класс, который сравнивает набранный код с этим. null: не установлен. */
    val handler: String? = null,
    /** Кроме этого экрана, код ничего не открывает и не меняет. */
    val opens: CodeIntent? = null,
) {
    /** Не найдено ни одного действия. */
    fun isEmpty() = launches.isEmpty() && signals.isEmpty() && callbacks.isEmpty() && messages.isEmpty()
}

/**
 * Прогоняет обработчик кодов много раз, каждый раз меняя исход одной ещё не пройденной развилки.
 * Первый прогон идёт с настоящими свойствами телефона, следующие показывают, какие коды и действия
 * появились бы при других.
 */
internal class Explorer(
    private val program: Program,
    private val budget: Budget,
    private val codePattern: Regex = Machine.PLAIN_CODE,
) {

    private class Visit(val world: World, val trace: Trace)

    private val idle = HashMap<Pair<Entry, World>, Trace>()

    /** Обработчик: прогон в заданных условиях с заданным кодом (null: код, не известный программе). */
    fun interface Entry {
        fun run(machine: Machine, code: String?)
    }

    /** Есть ли что-то, что проследить не удалось: значит, список кодов может быть неполным. */
    var isIncomplete = false
        private set

    fun hiddenCodes(entry: Entry): Map<String, Behaviour> {
        val covered = HashSet<Pair<String, Boolean>>()
        val visits = visit(entry, null, World(), covered, MAX_VISITS)
        val base = visits.firstOrNull() ?: return emptyMap()
        if (visits.any { it.trace.isOpaque } || base.trace.isStopped) isIncomplete = true

        val codes = LinkedHashMap<String, String?>()
        for (visit in visits) for ((code, handler) in visit.trace.compared) codes.putIfAbsent(code, handler)
        return codes.mapValues { (code, handler) -> hiddenCode(entry, code, visits, covered).copy(handler = handler) }
    }

    private fun hiddenCode(entry: Entry, code: String, visits: List<Visit>, covered: Set<Pair<String, Boolean>>): Behaviour =
        if (code in visits.first().trace.compared) {
            // Исход этой развилки неизвестен, а от него зависит, действует ли код.
            val depends = visits.any { code !in it.trace.compared && it.world.isOneUnknownAway() }
            behaviour(entry, code, World(), covered, if (depends) CodeState.CONDITION_UNVERIFIED else CodeState.ACTIVE)
        } else {
            val visit = visits.filter { code in it.trace.compared }.minBy { it.world.facts.size * 100 + it.world.branches.size }
            val world = minimize(visit.world) { code in run(entry, it, null).compared }
            val conditions = conditions(world.facts)
            // Если время вышло, среди условий могли остаться лишние, и «другая прошивка» было бы выдумкой.
            val isKnown = conditions.any { it.isReadable } && !budget.isOver
            val state = if (isKnown) CodeState.OTHER_VARIANT else CodeState.CONDITION_UNVERIFIED
            val found = behaviour(entry, code, world, covered, state)
            if (conditions.isEmpty()) found else found.copy(state = state, conditions = conditions)
        }

    /**
     * Код из манифеста. Приёмник получает только его и часто даже не сверяет, поэтому сравнивать с
     * действиями «для любого другого кода» нельзя: они совпали бы.
     */
    fun declaredCode(entry: Entry, code: String): Behaviour =
        behaviour(entry, code, World(), emptySet(), CodeState.ACTIVE, idle = Trace())

    private fun behaviour(
        entry: Entry,
        code: String,
        world: World,
        covered: Set<Pair<String, Boolean>>,
        state: CodeState,
        idle: Trace = idle(entry, world),
    ): Behaviour {
        val direct = visit(entry, code, world, HashSet(covered), MAX_CODE_VISITS, followFacts = false)
        val effects = effects(direct.map { it.trace }, idle, state)
        if (!effects.isEmpty()) return effects

        // Код принят, но ничего не сделал. Выясняем, чего ему не хватило.
        val conditional = visit(entry, code, world, HashSet(covered), MAX_CODE_VISITS).filter { it.world.facts != world.facts }
        val useful = conditional.filter { !effects(listOf(it.trace), idle, state).isEmpty() }
            .minByOrNull { it.world.facts.size } ?: return effects
        val needed = minimize(useful.world, keep = world) { !effects(listOf(run(entry, it, code)), idle, state).isEmpty() }
        val missing = needed.facts - world.facts.keys
        val conditions = conditions(missing)
        val reached = if (conditions.any { it.isReadable }) CodeState.TARGET_UNAVAILABLE else CodeState.CONDITION_UNVERIFIED
        return effects(listOf(run(entry, needed, code)), idle, reached).copy(conditions = conditions)
    }

    /** Экран, который код открывает во всех прогонах одинаково. null: он делает и что-то другое, или видно не всё. */
    private fun opens(traces: List<Trace>, idle: Trace): CodeIntent? {
        if (traces.any { it.isStopped || it.isOpaque || it.savesData }) return null
        val only = traces.flatMapTo(HashSet()) { it.ownEffects() - idle.effects() }.singleOrNull()
        val launch = (only as? Launch)?.takeIf { it.kind == ComponentKind.ACTIVITY } ?: return null
        return traces.filter { launch in it.launches }.map { it.intents[launch] }.distinct().singleOrNull()
    }

    private fun effects(traces: List<Trace>, idle: Trace, state: CodeState) = Behaviour(
        state = state,
        conditions = emptyList(),
        launches = traces.flatMap { it.launches }.toSet() - idle.launches,
        signals = traces.flatMap { it.signals }.toSet() - idle.signals,
        callbacks = traces.flatMap { it.callbacks }.toSet() - idle.callbacks,
        messages = traces.flatMap { it.messages }.toSet() - idle.messages,
        isPartial = traces.any { it.isStopped || it.isOpaque },
        opens = opens(traces, idle),
    )

    private fun conditions(facts: Map<DeviceFact, String>) = facts.map { (fact, value) ->
        Condition(fact, value.takeIf { it != Machine.OTHER }, program.device.value(fact), program.device.isReadable(fact))
    }

    private fun World.isOneUnknownAway() =
        facts.isEmpty() && branches.size == 1 || branches.isEmpty() && facts.size == 1 && !program.device.isReadable(facts.keys.single())

    /** Убирает из условий всё, без чего [holds] остаётся верным. */
    private fun minimize(world: World, keep: World = World(), holds: (World) -> Boolean): World {
        var result = world
        for (fact in world.facts.keys - keep.facts.keys) {
            val smaller = result.copy(facts = result.facts - fact)
            if (holds(smaller)) result = smaller
        }
        for (site in world.branches.keys - keep.branches.keys) {
            val smaller = result.copy(branches = result.branches - site)
            if (holds(smaller)) result = smaller
        }
        return result
    }

    /** @param followFacts менять ли свойства телефона; иначе только исходы, которые вычислить не удалось */
    private fun visit(
        entry: Entry,
        code: String?,
        start: World,
        covered: MutableSet<Pair<String, Boolean>>,
        limit: Int,
        followFacts: Boolean = true,
    ): List<Visit> {
        val queue = ArrayDeque(listOf(start))
        val visits = ArrayList<Visit>()
        while (queue.isNotEmpty()) {
            if (visits.size >= limit || budget.isOver) {
                if (code == null) isIncomplete = true
                break
            }
            val world = queue.removeFirst()
            val trace = run(entry, world, code)
            visits += Visit(world, trace)
            for (choice in trace.choices) covered += choice.site to choice.outcome
            for (choice in trace.choices) {
                if (choice is Choice.OfFact && !followFacts) continue
                if (covered.add(choice.site to !choice.outcome)) queue += world + choice
            }
        }
        return visits
    }

    /** Что приёмник делает для кода, который ему незнаком. Для многих кодов это один и тот же прогон. */
    private fun idle(entry: Entry, world: World): Trace = idle.getOrPut(entry to world) { run(entry, world, null) }

    private fun run(entry: Entry, world: World, code: String?): Trace = Machine(program, world, codePattern).run { entry.run(this, code) }

    private companion object {
        const val MAX_VISITS = 400
        const val MAX_CODE_VISITS = 24
    }
}
