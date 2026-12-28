package ru.antikiller.analyzer.vm

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ThreeRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import java.util.EnumMap

/** Арифметика и преобразования. Дробные числа для поиска кодов не важны: результат неизвестен. */
internal object Arithmetic {

    /** Действие и тип из имени команды: `add-int/2addr` → `add`, `int`. */
    private val operations = Opcode.entries.associateWithTo(EnumMap(Opcode::class.java)) { opcode ->
        opcode.name.substringBefore('/').split('-').let { parts -> parts[0] to parts.getOrElse(1) { "" } }
    }

    fun compute(instruction: Instruction, get: (Int) -> Value): Value {
        val name = instruction.opcode.name
        val (operation, type) = operations.getValue(instruction.opcode)
        val left: Value
        val right: Value?
        when {
            instruction is ThreeRegisterInstruction -> {
                left = get(instruction.registerB)
                right = get(instruction.registerC)
            }
            instruction is NarrowLiteralInstruction && instruction is TwoRegisterInstruction -> {
                left = get(instruction.registerB)
                right = IntValue(instruction.narrowLiteral)
            }
            name.endsWith("/2addr") && instruction is TwoRegisterInstruction -> {
                left = get(instruction.registerA)
                right = get(instruction.registerB)
            }
            instruction is TwoRegisterInstruction -> {
                left = get(instruction.registerB)
                right = null
            }
            else -> return Unknown("I", (instruction as? OneRegisterInstruction)?.let { dependsOnDialed(get(it.registerA)) } == true)
        }
        val result = when {
            right == null -> convert(name, left)
            operation == "cmp" -> compare(left, right)
            type == "long" -> longs(operation, left, right)
            type == "float" || type == "double" -> null
            else -> ints(operation, left, right)
        }
        return result ?: Unknown(resultType(name), dependsOnDialed(left) || right != null && dependsOnDialed(right))
    }

    private fun ints(operation: String, left: Value, right: Value): Value? {
        val a = (left as? IntValue)?.value ?: return null
        val b = (right as? IntValue)?.value ?: return null
        return when (operation) {
            "add" -> a + b
            "sub" -> a - b
            "rsub" -> b - a
            "mul" -> a * b
            "div" -> if (b == 0) return null else a / b
            "rem" -> if (b == 0) return null else a % b
            "and" -> a and b
            "or" -> a or b
            "xor" -> a xor b
            "shl" -> a shl b
            "shr" -> a shr b
            "ushr" -> a ushr b
            else -> return null
        }.let { IntValue(it) }
    }

    private fun longs(operation: String, left: Value, right: Value): Value? {
        val a = (left as? LongValue)?.value ?: return null
        val b = (right as? LongValue)?.value ?: (right as? IntValue)?.value?.toLong() ?: return null
        return when (operation) {
            "add" -> a + b
            "sub" -> a - b
            "mul" -> a * b
            "div" -> if (b == 0L) return null else a / b
            "rem" -> if (b == 0L) return null else a % b
            "and" -> a and b
            "or" -> a or b
            "xor" -> a xor b
            "shl" -> a shl b.toInt()
            "shr" -> a shr b.toInt()
            "ushr" -> a ushr b.toInt()
            else -> return null
        }.let { LongValue(it) }
    }

    private fun compare(left: Value, right: Value): Value? {
        val a = (left as? LongValue)?.value ?: return null
        val b = (right as? LongValue)?.value ?: return null
        return IntValue(a.compareTo(b))
    }

    private fun convert(name: String, value: Value): Value? = when (value) {
        is IntValue -> when (name) {
            "neg-int" -> IntValue(-value.value)
            "not-int" -> IntValue(value.value.inv())
            "int-to-long" -> LongValue(value.value.toLong())
            "int-to-byte" -> IntValue(value.value.toByte().toInt())
            "int-to-char" -> IntValue(value.value and 0xffff)
            "int-to-short" -> IntValue(value.value.toShort().toInt())
            else -> null
        }
        is LongValue -> when (name) {
            "neg-long" -> LongValue(-value.value)
            "not-long" -> LongValue(value.value.inv())
            "long-to-int" -> IntValue(value.value.toInt())
            else -> null
        }
        is DialedNumber -> if (name == "int-to-long" || name == "long-to-int") value else null
        else -> null
    }

    private fun resultType(name: String): String = when {
        "-to-" in name -> name.substringAfterLast("-to-").let { if (it == "long") "J" else if (it == "double") "D" else if (it == "float") "F" else "I" }
        name.startsWith("cmp") -> "I"
        "long" in name -> "J"
        "double" in name -> "D"
        "float" in name -> "F"
        else -> "I"
    }
}
