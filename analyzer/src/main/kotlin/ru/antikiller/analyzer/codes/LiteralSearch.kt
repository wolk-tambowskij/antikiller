package ru.antikiller.analyzer.codes

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef
import com.android.tools.smali.dexlib2.dexbacked.DexBackedMethod
import com.android.tools.smali.dexlib2.dexbacked.reference.DexBackedStringReference
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.apk.DexMethod
import ru.antikiller.analyzer.vm.Budget
import ru.antikiller.analyzer.vm.Machine
import ru.antikiller.analyzer.vm.Program

/**
 * Ищет в «Телефоне» и инженерных меню коды вида `*#899#`, которые сравниваются со всем набранным номером.
 *
 * Сначала по списку строк находит классы с такими литералами, затем прогоняет их методы, как приёмники:
 * в одной программе бывают коды для телефонов разных производителей.
 */
internal class LiteralSearch(private val program: Program, private val budget: Budget) {

    private val dex = program.dex

    fun codes(): Map<String, Behaviour> {
        /** Код и класс, в котором он записан. */
        val literals = LinkedHashMap<String, String>()
        val owners = LinkedHashSet<String>()
        dex.forEachDex { file ->
            if (budget.isOver) return@forEachDex
            val wanted = literals(file.stringSection)
            if (wanted.isEmpty()) return@forEachDex
            wanted.values.forEach { literals.putIfAbsent(it, "") }
            for (definition in file.classes) {
                if (budget.isOver) break
                val used = literalsIn(definition, wanted)
                if (used.isEmpty()) continue
                owners += definition.type
                used.filter { literals[it] == "" }.forEach { literals[it] = definition.type }
            }
        }
        // Что делают стандартные коды, известно и так, а прогон «Телефона» ради них занимает минуту.
        if (literals.keys.all { it in CodeCatalog.STANDARD }) return literals.mapValues { unknown(it.value) }

        val result = LinkedHashMap<String, Behaviour>()
        for (method in entries(owners)) {
            if (budget.isOver) break
            val explorer = Explorer(program, budget, LITERAL)
            for ((code, behaviour) in explorer.hiddenCodes { machine, code -> machine.probe(method, code) }) {
                if (!isSecretLiteral(code)) continue
                val known = result[code]
                // Один код могут проверять несколько методов: важнее тот, где видно, что он открывает.
                if (known == null || known.launches.isEmpty() && behaviour.launches.isNotEmpty()) result[code] = behaviour
            }
        }
        for ((literal, owner) in literals) result.getOrPut(literal) { unknown(owner) }
        return result
    }

    /** Номера подходящих строк. По формату dex строки отсортированы, поэтому перебирать все не нужно. */
    private fun literals(strings: List<String>): Map<Int, String> {
        val start = strings.binarySearch(PREFIX).let { if (it < 0) -it - 1 else it }
        return (start until strings.size).asSequence().map { it to strings[it] }
            .takeWhile { (_, text) -> text.startsWith(PREFIX) }
            .filter { (_, text) -> isSecretLiteral(text) }
            .toMap()
    }

    private fun literalsIn(definition: DexBackedClassDef, literals: Map<Int, String>): Set<String> =
        definition.methods.flatMapTo(LinkedHashSet()) { method ->
            instructions(method).mapNotNull { instruction ->
                if (instruction.opcode != Opcode.CONST_STRING && instruction.opcode != Opcode.CONST_STRING_JUMBO) return@mapNotNull null
                literals[((instruction as ReferenceInstruction).reference as DexBackedStringReference).stringIndex]
            }
        }

    /** Что делает код, проследить не удалось, но класс, в котором он записан, известен. */
    private fun unknown(owner: String) = UNKNOWN.copy(handler = owner.takeIf(Machine::isReadable))

    /** Методы, получающие строку: в классах с литералами и в классах, которые обращаются к ним напрямую. */
    private fun entries(owners: Set<String>): List<DexMethod> {
        val callers = LinkedHashSet<String>()
        dex.forEachDex { file ->
            if (budget.isOver || file.typeSection.none { it in owners }) return@forEachDex
            for (definition in file.classes) {
                if (budget.isOver) return@forEachDex
                if (definition.type in owners || !definition.methods.any(::takesText)) continue
                val calls = definition.methods.any { method ->
                    takesText(method) && instructions(method).any { instruction ->
                        ((instruction as? ReferenceInstruction)?.takeIf { it.opcode.name.startsWith("invoke") }?.reference as? MethodReference)
                            ?.definingClass in owners
                    }
                }
                if (calls) callers += definition.type
            }
        }
        // Вызывающие методы первыми: в них видны и условия, и то, что открывается.
        return (callers.take(MAX_CALLERS) + owners).flatMap { type ->
            dex.find(type)?.methods?.values.orEmpty().filter { method ->
                method.hasCode && takesText(method.method) && (type in owners || calls(method, owners))
            }
        }
    }

    private fun calls(method: DexMethod, owners: Set<String>) = method.body?.instructions.orEmpty().any {
        ((it as? ReferenceInstruction)?.reference as? MethodReference)?.definingClass in owners
    }

    private fun instructions(method: DexBackedMethod): Iterable<Instruction> = method.implementation?.instructions ?: emptyList()

    private fun takesText(method: MethodReference) =
        method.parameterTypes.any { it.toString() == "Ljava/lang/String;" || it.toString() == "Ljava/lang/CharSequence;" }

    companion object {
        private const val MAX_CALLERS = 40
        private const val PREFIX = "*#"
        private val LITERAL = Regex("""\*#[0-9*#]{1,15}#""")
        private val UNKNOWN = Behaviour(
            CodeState.CONDITION_UNVERIFIED, emptyList(), emptySet(), emptySet(), emptySet(), emptySet(), isPartial = true,
        )

        /**
         * Запросы к оператору из GSM 02.30: переадресация, запрет вызовов, определитель номера и подобные.
         * Их обрабатывает сеть, секретными кодами они не считаются.
         */
        private val OPERATOR_SERVICES = setOf(
            "002", "004", "03", "04", "042", "05", "052", "21", "30", "31", "33", "330", "331", "332", "333", "35", "351", "353",
            "43", "61", "62", "67", "76", "77", "300",
        )
        private val OPERATOR = Regex("""\*#(\d{2,3})(\*[0-9]*)*#""")

        fun isSecretLiteral(text: String): Boolean {
            if (!LITERAL.matches(text)) return false
            // Обёртка *#*#код#*#* без цифр внутри или с чужим кодом разбирается по приёмникам, а не здесь.
            if (text.none { it.isDigit() } || text.startsWith("*#*#")) return false
            return OPERATOR.matchEntire(text)?.groupValues?.get(1) !in OPERATOR_SERVICES
        }
    }
}
