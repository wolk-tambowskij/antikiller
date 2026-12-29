package ru.antikiller.analyzer.killers

import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.value.IntEncodedValue
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.DexClasses

/**
 * Краткое описание фирменного механизма по его коду: какие у него методы, какие тексты в них
 * встречаются и что они вызывают. По нему видно, какие команды служба понимает, чьё разрешение
 * проверяет и где хранит свои списки. Самого кода в описании нет.
 */
class ServiceOutline(private val apk: ApkArchive, private val maxLoadedBytes: Long = 24L shl 20) {

    /** @param word часть имени класса вместе с пакетом, без учёта регистра */
    fun read(word: String): List<String> {
        val classes = ArrayList<Pair<String, List<String>>>()
        DexClasses(apk, maxLoadedBytes).forEachDex { dex ->
            dex.classes.filter { word.lowercase() in it.type.lowercase() && !GENERATED.containsMatchIn(it.type) }
                .mapTo(classes) { it.type to describe(it) }
        }
        return classes.sortedBy { it.first }.flatMap { it.second }
    }

    private fun describe(type: DexBackedClassDef): List<String> = buildList {
        val parents = (listOfNotNull(type.superclass) + type.interfaces).filter { it != DexClasses.OBJECT }.joinToString { short(it) }
        add(full(type.type) + if (parents.isEmpty()) "" else " : $parents")
        for (field in type.staticFields) {
            val value = when (val value = field.initialValue) {
                is IntEncodedValue -> "${value.value}"
                is StringEncodedValue -> quote(value.value)
                else -> continue
            }
            add("  ${field.name} = $value")
        }
        for (method in type.methods) {
            if (method.accessFlags and (SYNTHETIC or BRIDGE) != 0) continue
            add("  ${method.name}(${method.parameterTypes.joinToString { short(it) }}): ${short(method.returnType)}")
            val references = method.implementation?.instructions?.toList().orEmpty().mapNotNull { (it as? ReferenceInstruction)?.reference }
            val strings = references.filterIsInstance<StringReference>().map { quote(it.string) }.distinct()
            // Обращение к полям, своим и чужим, показывает, где лежит список и что его меняет.
            val fields = references.filterIsInstance<FieldReference>().filterNot { GENERATED.containsMatchIn(it.definingClass) }
                .map { if (it.definingClass == type.type) it.name else "${short(it.definingClass)}.${it.name}" }
            val calls = references.filterIsInstance<MethodReference>().filter { call -> NOISE.none(call.definingClass::startsWith) }
                .map { "${short(it.definingClass)}.${it.name}" }
            if (strings.isNotEmpty()) add("    " + strings.joinToString(" "))
            (fields + calls).distinct().takeIf { it.isNotEmpty() }?.let { add("    -> " + it.joinToString()) }
        }
    }

    private fun quote(text: String) = "\"" + text.take(MAX_TEXT).replace("\n", "\\n") + "\""

    private fun full(type: String) = type.removePrefix("L").removeSuffix(";").replace('/', '.')

    private fun short(type: String): String {
        val item = type.trimStart('[')
        val name = PRIMITIVES[item] ?: full(item).let { full ->
            val last = full.substringAfterLast('.')
            // После сокращения имён в коде полно классов с именем «a»: без пакета их не различить.
            if (last.length > MAX_CUT) last else full.split('.').takeLast(2).joinToString(".")
        }
        return name + "[]".repeat(type.length - item.length)
    }

    private companion object {
        const val SYNTHETIC = 0x1000
        const val BRIDGE = 0x40
        const val MAX_TEXT = 200
        const val MAX_CUT = 2

        /** Номера ресурсов и сведения о сборке ни о чём не говорят. */
        val GENERATED = Regex("""/(R(\$\w+)?|BuildConfig);$""")

        /** Обычная работа с текстом, числами и журналом. */
        val NOISE = listOf(
            "Ljava/lang/String", "Ljava/lang/Integer;", "Ljava/lang/Long;", "Ljava/lang/Boolean;", "Ljava/lang/Object;", "Ljava/util/Iterator;",
            "Landroid/util/Log;", "Landroid/util/Slog;", "Lkotlin/jvm/internal/",
        )
        val PRIMITIVES = mapOf(
            "V" to "void", "Z" to "boolean", "B" to "byte", "S" to "short", "C" to "char", "I" to "int", "J" to "long", "F" to "float", "D" to "double",
        )
    }
}
