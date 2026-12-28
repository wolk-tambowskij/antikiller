package ru.antikiller.analyzer.codes

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.Signal
import ru.antikiller.analyzer.SignalKind
import ru.antikiller.analyzer.apk.DexClass
import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.apk.DexMethod
import ru.antikiller.analyzer.vm.Machine
import ru.antikiller.analyzer.vm.Program
import ru.antikiller.analyzer.vm.World

/**
 * Ищет опасные признаки в экранах и службах, которые открывает код. Что там нажмёт владелец, заранее
 * неизвестно, поэтому смотрим все методы компонента и считаем переходы между классами.
 */
internal class RiskScan(private val program: Program) {

    private val dex = program.dex
    private val fields = HashMap<String, List<String>>()

    private val cache = HashMap<String, List<Signal>>()

    /** Признаки компонента [type] (1 переход от обработчика) и классов, к которым он обращается (2 перехода). */
    fun component(type: String): List<Signal> = cache.getOrPut(type) { scan(type) }

    private class Step(val method: DexMethod, val hops: Int)

    private fun scan(type: String): List<Signal> {
        val start = dex.find(type) ?: return emptyList()
        val result = LinkedHashSet<Signal>()
        val seen = HashSet<String>()
        val queue = ArrayDeque<Step>()

        fun visit(method: DexMethod, hops: Int) {
            if (hops <= MAX_HOPS && method.hasCode && seen.add(method.id)) queue += Step(method, hops)
        }

        fun visitClass(definition: DexClass, hops: Int) {
            if (hops <= MAX_HOPS) group(definition).forEach { member -> member.methods.values.forEach { visit(it, hops) } }
        }

        // Унаследованный код принадлежит экрану так же, как его собственный.
        dex.lineage(type).mapNotNull(dex::find).forEach { visitClass(it, 1) }
        if (queue.isEmpty()) visitClass(start, 1)

        while (queue.isNotEmpty() && seen.size < MAX_METHODS && !program.budget.isOver) {
            val step = queue.removeFirst()
            val owner = step.method.owner.type
            val texts = HashMap<Int, String>()
            var systemFile: String? = null
            var writesFile = false
            for (instruction in step.method.body?.instructions.orEmpty()) {
                val reference = (instruction as? ReferenceInstruction)?.reference
                when {
                    reference is StringReference -> {
                        if (SignalRules.isSystemFile(reference.string)) systemFile = reference.string
                        texts[(instruction as OneRegisterInstruction).registerA] = reference.string
                        SignalRules.ofString(reference.string)?.let { result += signal(it, owner, step.hops) }
                    }
                    reference is FieldReference && instruction.opcode == Opcode.SGET_OBJECT && reference.type == Machine.STRING -> {
                        val register = (instruction as OneRegisterInstruction).registerA
                        val values = staticTexts(reference)
                        val path = values.firstOrNull(SignalRules::isSystemFile)
                        if (path != null) systemFile = path
                        (path ?: values.firstOrNull())?.let { texts[register] = it } ?: texts.remove(register)
                    }
                    instruction.opcode in MOVES -> {
                        val move = instruction as TwoRegisterInstruction
                        texts[move.registerB]?.let { texts[move.registerA] = it } ?: texts.remove(move.registerA)
                    }
                    reference is MethodReference -> {
                        if (SignalRules.isFileWriter(reference.definingClass, reference.name)) writesFile = true
                        val registers = when (instruction) {
                            is RegisterRangeInstruction -> List(instruction.registerCount) { instruction.startRegister + it }
                            is FiveRegisterInstruction -> listOf(
                                instruction.registerC, instruction.registerD, instruction.registerE, instruction.registerF, instruction.registerG,
                            ).take(instruction.registerCount)
                            else -> emptyList()
                        }
                        program.rules.ofCall(reference.definingClass, reference.name) { registers.mapNotNull(texts::get) }
                            ?.let { result += signal(it, owner, step.hops) }
                        val target = dex.resolve(reference.definingClass, DexClasses.signature(reference))
                        if (target != null) {
                            if (target.isNative) result += signal(SignalKind.NATIVE_CODE to target.name, owner, step.hops)
                            visit(target, step.hops + distance(owner, target.owner.type))
                        }
                    }
                    reference is TypeReference && (instruction.opcode == Opcode.NEW_INSTANCE || instruction.opcode == Opcode.CONST_CLASS) -> {
                        // Кнопку, фрагмент или следующий экран вызовет уже система, поэтому берём класс целиком.
                        val created = dex.find(reference.type)
                        if (created != null && isCalledBySystem(created)) visitClass(created, step.hops + distance(owner, created.type))
                        (instruction as? OneRegisterInstruction)?.let { texts.remove(it.registerA) }
                    }
                    instruction is OneRegisterInstruction && instruction.opcode.setsRegister() -> texts.remove(instruction.registerA)
                }
            }
            systemFile?.takeIf { writesFile }?.let { result += signal(SignalKind.SYSTEM_FILE_WRITE to it, owner, step.hops) }
        }
        return result.toList()
    }

    /** Значение поля, а если его выбирают по ходу дела, все строки, из которых могли выбрать. */
    private fun staticTexts(field: FieldReference): List<String> = fields.getOrPut("${field.definingClass}${field.name}") {
        val definition = dex.find(field.definingClass) ?: return@getOrPut emptyList()
        var value: String? = null
        Machine(program, World()).run { value = staticText(field) }
        value?.let(::listOf) ?: definition.methods["<clinit>()V"]?.body?.strings.orEmpty()
    }

    private fun signal(found: Pair<SignalKind, String>, owner: String, hops: Int) =
        Signal(found.first, Machine.simpleName(owner), found.second, hops)

    /** Класс вместе с вложенными и созданными компилятором: для подсчёта переходов это одно целое. */
    private fun group(definition: DexClass): List<DexClass> {
        val outer = outer(definition.type)
        return listOf(definition) + dex.nested(definition, "${outer.removeSuffix(";")}$").filter { it.type != definition.type }
    }

    private fun distance(from: String, to: String) = if (outer(from) == outer(to)) 0 else 1

    private fun outer(type: String): String {
        val cut = type.indexOf('$', type.lastIndexOf('/') + 2)
        return if (cut < 0) type else type.substring(0, cut) + ";"
    }

    private fun isCalledBySystem(definition: DexClass): Boolean {
        val lineage = dex.lineage(definition.type)
        return lineage.last() != DexClasses.OBJECT || definition.interfaces.isNotEmpty()
    }

    companion object {
        private const val MAX_HOPS = 2
        private const val MAX_METHODS = 4_000
        private val MOVES = setOf(Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16)

        fun risk(signals: Collection<Signal>): Risk = signals.maxOfOrNull { signal ->
            when {
                signal.hops <= 1 -> signal.kind.risk
                // Издалека достаточно подозрения, но только по серьёзным признакам.
                signal.hops == 2 && signal.kind.risk > Risk.UNVERIFIED -> Risk.UNVERIFIED
                else -> Risk.VIEW
            }
        } ?: Risk.VIEW
    }
}
