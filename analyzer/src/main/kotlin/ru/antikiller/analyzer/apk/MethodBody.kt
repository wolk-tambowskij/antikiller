package ru.antikiller.analyzer.apk

import com.android.tools.smali.dexlib2.dexbacked.DexBackedMethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

/** Разобранное тело метода: команды подряд и их адреса, чтобы переходить по смещениям. */
internal class MethodBody(implementation: DexBackedMethodImplementation) {
    val registerCount = implementation.registerCount
    val instructions: Array<Instruction> = implementation.instructions.toList().toTypedArray()
    private val addresses = IntArray(instructions.size + 1).also { result ->
        instructions.forEachIndexed { index, instruction -> result[index + 1] = result[index] + instruction.codeUnits }
    }
    private val tries = implementation.tryBlocks.map { block ->
        Guard(
            start = block.startCodeAddress,
            end = block.startCodeAddress + block.codeUnitCount,
            handlers = block.exceptionHandlers.map { it.exceptionType to it.handlerCodeAddress },
        )
    }

    /** Строки метода: по ним восстанавливается код, когда сравнивается только его хэш. */
    val strings: List<String> by lazy {
        instructions.mapNotNull { ((it as? ReferenceInstruction)?.reference as? StringReference)?.string }.distinct()
    }

    private val calls = arrayOfNulls<Call>(instructions.size)

    private val fields = arrayOfNulls<Field>(instructions.size)

    /** Какой метод вызывает команда [index]. dexlib2 каждый раз читает имена из файла заново, поэтому запоминаем. */
    fun call(index: Int): Call? = calls[index] ?: run {
        val reference = (instructions[index] as? ReferenceInstruction)?.reference as? MethodReference ?: return null
        Call(reference).also { calls[index] = it }
    }

    /** К какому полю обращается команда [index]. */
    fun field(index: Int): Field = fields[index] ?: run {
        Field((instructions[index] as ReferenceInstruction).reference as FieldReference).also { fields[index] = it }
    }

    fun address(index: Int) = addresses[index]

    fun indexAt(address: Int): Int {
        val index = addresses.binarySearch(address)
        check(index in instructions.indices) { "bad branch target" }
        return index
    }

    fun handlers(index: Int): List<Pair<String?, Int>> {
        val address = addresses[index]
        return tries.filter { address >= it.start && address < it.end }.flatMap { it.handlers }
    }

    class Call(reference: MethodReference) {
        val owner: String = reference.definingClass
        val name: String = reference.name
        val returnType: String = reference.returnType
        val parameterTypes: List<String> = reference.parameterTypes.map { it.toString() }
        val signature = DexClasses.signature(reference)
    }

    class Field(reference: FieldReference) {
        val owner: String = reference.definingClass
        val name: String = reference.name
        val type: String = reference.type
        /** Имя и тип: в одном классе бывают поля с одинаковыми именами. */
        val key = "$name:$type"
    }

    private class Guard(val start: Int, val end: Int, val handlers: List<Pair<String?, Int>>)
}
