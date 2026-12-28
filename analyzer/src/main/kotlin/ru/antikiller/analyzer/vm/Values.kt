package ru.antikiller.analyzer.vm

import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.codes.CodeExtra
import ru.antikiller.analyzer.codes.CodeIntent
import ru.antikiller.analyzer.codes.ExtraKind

/** Откуда взялось значение. Нужно, чтобы понять, от чего зависит условие. */
internal sealed interface Origin {
    /** Набранный код или строка, в которую он входит. */
    data object Dialed : Origin

    /** Свойство системы, марка телефона, наличие приложения. */
    data class Fact(val fact: DeviceFact) : Origin
}

internal sealed class Value

/** `int`, `boolean`, `char`, `short`, `byte`, а также нулевая ссылка: в dex это одна и та же константа 0. */
internal class IntValue(val value: Int, val origin: Origin? = null) : Value()
internal class LongValue(val value: Long) : Value()
internal class FloatValue(val value: Float) : Value()
internal class DoubleValue(val value: Double) : Value()
internal class Text(val value: String, val origin: Origin? = null) : Value()
internal class ClassValue(val type: String) : Value()
internal class ArrayValue(val type: String, val items: Array<Value>) : Value()

/** Хэш строки, пришедшей из условия: по нему `switch` выбирает ветку до обычного сравнения. */
internal class HashValue(val source: Value) : Value()

/**
 * Набранный код, про который известно только то, что он не равен ни одной строке из программы.
 * [prefix] и [suffix] появляются, когда код лежит внутри адреса `android_secret_code://…`.
 */
internal class Dialed(val prefix: String = "", val suffix: String = "") : Value() {
    /** Код, при котором строка совпала бы с [text], или null, если такого кода нет. */
    fun codeFor(text: String): String? =
        if (text.length > prefix.length + suffix.length && text.startsWith(prefix) && text.endsWith(suffix)) {
            text.substring(prefix.length, text.length - suffix.length)
        } else {
            null
        }
}

/** Набранный код, превращённый в число. */
internal object DialedNumber : Value()

/** Объект приложения или библиотеки. Для библиотечных классов содержимое лежит в [content]. */
internal class Instance(val type: String, var content: Any? = null) : Value() {
    val fields = HashMap<String, Value>()
}

/** Значение, которое вычислить не удалось. [dialed] отмечает, что оно зависит от набранного кода. */
internal class Unknown(val type: String, val dialed: Boolean = false) : Value() {
    val fields = HashMap<String, Value>()
}

internal val ZERO = IntValue(0)
internal val ONE = IntValue(1)

internal fun bool(value: Boolean): Value = if (value) ONE else ZERO

internal fun defaultValue(type: String): Value = when (type) {
    "J" -> LongValue(0)
    "F" -> FloatValue(0f)
    "D" -> DoubleValue(0.0)
    else -> ZERO
}

internal fun isNull(value: Value) = value is IntValue && value.value == 0

/** Строка, даже если она лежит в объекте `String`, созданном через конструктор. */
internal fun unwrap(value: Value): Value = ((value as? Instance)?.content as? Value) ?: value

internal fun textOf(value: Value): String? = (unwrap(value) as? Text)?.value

internal fun intOf(value: Value): Int? = (unwrap(value) as? IntValue)?.value

/** Набранный номер короткий. Массив длиннее этого служит таблицей, и просматривать его каждый раз целиком незачем. */
private const val MAX_CHECKED = 256

internal fun dependsOnDialed(value: Value, depth: Int = 0): Boolean = when (value) {
    is Text -> value.origin == Origin.Dialed
    is Dialed, DialedNumber -> true
    is HashValue -> dependsOnDialed(value.source)
    is Unknown -> value.dialed
    is Instance -> depth < 3 && contentOf(value).any { dependsOnDialed(it, depth + 1) }
    is ArrayValue -> depth < 3 && (0 until minOf(value.items.size, MAX_CHECKED)).any { dependsOnDialed(value.items[it], depth + 1) }
    else -> false
}

private fun contentOf(instance: Instance): Collection<Value> = when (val content = instance.content) {
    is Value -> listOf(content)
    is IntentContent -> content.extras.values + content.data
    is Items -> content.list
    is Pairs -> content.entries.map { it.second }
    else -> emptyList()
}

internal class IntentContent(
    var action: Value = ZERO,
    var data: Value = ZERO,
    var packageName: String? = null,
    var className: String? = null,
    val extras: Extras = Extras(),
) {
    var flags = 0
    val categories = LinkedHashSet<String>()

    /** false: в намерении есть то, чего здесь не видно, и повторить его точно нельзя. */
    var isExact = true

    /** @return null, если хоть что-то в намерении неизвестно */
    fun repeatable(): CodeIntent? {
        if (!isExact || !isKnown(action)) return null
        val address = (data as? Instance)?.content as? UriText
        if (address == null && !isNull(data) || address != null && textOf(address.text) == null) return null
        return CodeIntent(
            packageName, className, textOf(action), address?.let { textOf(it.text) }, categories.toList(), flags,
            extras.repeatable() ?: return null,
        )
    }

    private fun isKnown(text: Value) = isNull(text) || textOf(text) != null
}

/** Дополнительные данные намерения. Общие с `Bundle`, который из него достали. */
internal class Extras : LinkedHashMap<String, Value>() {
    /** Тип каждого значения: `true` и `1` в байт-коде неотличимы. */
    val kinds = HashMap<String, ExtraKind?>()
    var isExact = true

    fun include(other: Extras) {
        putAll(other)
        kinds += other.kinds
        isExact = isExact && other.isExact
    }

    fun repeatable(): List<CodeExtra>? {
        if (!isExact) return null
        return map { (name, value) ->
            val kind = kinds[name] ?: return null
            val text = when (kind) {
                ExtraKind.TEXT -> textOf(value) ?: if (isNull(value)) null else return null
                ExtraKind.INT -> (intOf(value) ?: return null).toString()
                ExtraKind.LONG -> ((unwrap(value) as? LongValue) ?: return null).value.toString()
                ExtraKind.BOOLEAN -> (intOf(value) ?: return null).let { it != 0 }.toString()
            }
            CodeExtra(name, kind, text)
        }
    }
}

/** Адрес `Uri` как текст. */
internal class UriText(val text: Value)
internal class FilePath(val path: String)

/** Список, множество, поток или итератор: порядок и содержимое, без различий между классами. */
internal class Items(val list: MutableList<Value>) {
    var position = 0
}

internal class Pairs(val entries: MutableList<Pair<Value, Value>> = ArrayList())
internal class OptionalContent(val value: Value?)
internal class ComponentContent(val packageName: String?, val className: String?)
internal class MethodContent(val type: String, val name: String)

/** Открытый файл из assets. */
internal class Lines(val lines: List<String>) {
    var position = 0
}
