package ru.antikiller.analyzer.codes

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.SwitchPayload
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import ru.antikiller.analyzer.apk.DexClass
import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.apk.DexMethod
import ru.antikiller.analyzer.vm.Library
import ru.antikiller.analyzer.vm.Program

/**
 * Запасной поиск, когда исполнить приёмник до конца не вышло: обходит достижимые из него классы и
 * берёт числа, которые с чем-то сравниваются. Точности здесь меньше, поэтому такие коды всегда
 * помечаются «условие не проверено».
 */
internal class StaticSearch(private val program: Program) {

    private val dex = program.dex

    fun codes(receiver: String): Set<String> {
        val start = dex.find(receiver) ?: return emptySet()
        val result = LinkedHashSet<String>()
        val classes = LinkedHashSet<String>()
        val queue = ArrayDeque<DexClass>()

        fun visit(definition: DexClass) {
            if (classes.size < MAX_CLASSES && classes.add(definition.type)) queue += definition
        }

        visit(start)
        namesInAssets().forEach(::visit)
        while (queue.isNotEmpty()) {
            program.budget.checkCancelled()
            val definition = queue.removeFirst()
            dex.nested(definition, "${definition.type.removeSuffix(";")}$").forEach(::visit)
            for (method in definition.methods.values) {
                result += compared(method)
                for (instruction in method.body?.instructions.orEmpty()) {
                    val type = when (val reference = (instruction as? ReferenceInstruction)?.reference) {
                        is MethodReference -> reference.definingClass
                        is TypeReference -> reference.type
                        else -> null
                    } ?: continue
                    // Дальше соседних пакетов ходить незачем: там библиотеки.
                    if (samePackage(type, receiver)) dex.find(type)?.let(::visit)
                }
            }
        }
        return result
    }

    /** Классы, перечисленные в assets и META-INF/services: приложение создаёт их через отражение. */
    private fun namesInAssets(): List<DexClass> =
        (program.apk.names("META-INF/services/") + program.apk.names("assets/"))
            .filter { program.apk.size(it) in 1..MAX_ASSET }
            .flatMap { program.apk.read(it)?.decodeToString().orEmpty().lines().take(MAX_LINES) }
            .map { it.substringBefore('#').trim() }
            .filter { CLASS_NAME.matches(it) }
            .mapNotNull { dex.find(Library.typeName(it)) }

    private fun compared(method: DexMethod): Set<String> {
        val body = method.body ?: return emptySet()
        val result = LinkedHashSet<String>()
        val numbers = HashMap<Int, String>()
        for (instruction in body.instructions) {
            val reference = (instruction as? ReferenceInstruction)?.reference
            when {
                reference is StringReference -> {
                    val register = (instruction as OneRegisterInstruction).registerA
                    if (CODE.matches(reference.string)) numbers[register] = reference.string else numbers.remove(register)
                }
                reference is MethodReference && isComparison(reference) ->
                    registers(instruction).mapNotNullTo(result) { numbers[it] }
                instruction.opcode == Opcode.APUT_OBJECT -> numbers[(instruction as OneRegisterInstruction).registerA]?.let(result::add)
                instruction.opcode == Opcode.FILLED_NEW_ARRAY || instruction.opcode == Opcode.FILLED_NEW_ARRAY_RANGE ->
                    registers(instruction).mapNotNullTo(result) { numbers[it] }
                instruction is SwitchPayload -> {
                    val keys = instruction.switchElements.map { it.key }.toSet()
                    body.strings.filterTo(result) { CODE.matches(it) && it.hashCode() in keys }
                }
                instruction is OneRegisterInstruction && instruction.opcode.setsRegister() -> numbers.remove(instruction.registerA)
            }
        }
        return result
    }

    private fun registers(instruction: Any): List<Int> = when (instruction) {
        is RegisterRangeInstruction -> List(instruction.registerCount) { instruction.startRegister + it }
        is FiveRegisterInstruction -> listOf(
            instruction.registerC, instruction.registerD, instruction.registerE, instruction.registerF, instruction.registerG,
        ).take(instruction.registerCount)
        else -> emptyList()
    }

    private fun isComparison(reference: MethodReference): Boolean {
        if (reference.name in COMPARISONS) return true
        // Обфусцированная обёртка над equals: статический метод (Object, Object) → boolean.
        return reference.returnType == "Z" && reference.parameterTypes.size == 2 &&
            reference.parameterTypes.all { it.toString() == DexClasses.OBJECT || it.toString() == "Ljava/lang/String;" }
    }

    private fun samePackage(type: String, other: String): Boolean {
        fun root(name: String) = name.split('/').take(3).joinToString("/")
        return root(type) == root(other)
    }

    private companion object {
        const val MAX_CLASSES = 400
        const val MAX_ASSET = 100_000L
        const val MAX_LINES = 1_000
        val CODE = Regex("""\d{1,15}""")
        val CLASS_NAME = Regex("""[A-Za-z_][\w$]*(\.[A-Za-z_][\w$]*)+""")
        val COMPARISONS = setOf("equals", "equalsIgnoreCase", "contentEquals", "contains", "of", "asList", "areEqual", "matches", "endsWith")
    }
}
