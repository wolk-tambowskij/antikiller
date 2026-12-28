package ru.antikiller.adb.shell

/** Значение в одинарных кавычках, как это делает сам adb (`escape_arg`). */
fun shellQuote(value: String): String {
    require('\u0000' !in value) { "NUL in shell argument" }
    return "'" + value.replace("'", "'\\''") + "'"
}

/**
 * Проверенное имя пакета. В команды подставляется только оно, а не произвольная строка.
 * Правило повторяет проверку Android: части через точку, каждая начинается с буквы.
 */
@JvmInline
value class PackageName private constructor(val value: String) {
    override fun toString(): String = value

    companion object {
        private val PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
        private const val MAX_LENGTH = 255

        fun parse(raw: String): PackageName? =
            if (raw.length <= MAX_LENGTH && PATTERN.matches(raw)) PackageName(raw) else null

        fun of(raw: String): PackageName =
            requireNotNull(parse(raw)) { "Bad package name: ${raw.take(80)}" }
    }
}
