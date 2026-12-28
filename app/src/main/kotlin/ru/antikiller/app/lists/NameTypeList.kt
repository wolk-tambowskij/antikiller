package ru.antikiller.app.lists

import ru.antikiller.adb.shell.PackageName

/**
 * Список вида `имя;тип#имя;тип`. Механизм разбирает его без проверок: на записи без типа чтение
 * обрывается, и весь список теряет силу.
 */
class NameTypeList private constructor(
    private val entries: List<Entry>,
    /** Записи, которые ничего не значат. В новый список они не попадут. */
    val broken: List<String>,
    /** Дочитает ли список сам механизм. */
    val isReadable: Boolean,
) {
    private data class Entry(val name: String, val type: String, val raw: String)

    val packages: List<String> get() = entries.filter { it.type == PACKAGE }.map { it.name }.distinct()

    /** Имена процессов. Их нельзя выбрать на экране, но и терять при сохранении нельзя. */
    val processes: List<String> get() = entries.filter { it.type == PROCESS }.map { it.name }.distinct()

    /** Добавляет и убирает приложения. Остальные записи остаются на своих местах и в том же виде. */
    fun with(added: Collection<String>, removed: Set<String>): NameTypeList {
        val kept = entries.filterNot { it.type == PACKAGE && it.name in removed }
        val known = kept.filter { it.type == PACKAGE }.map { it.name }.toSet()
        return NameTypeList(kept + added.distinct().filter { it !in known }.map(::packageEntry), emptyList(), isReadable = true)
    }

    override fun toString() = entries.joinToString(BETWEEN) { it.raw }

    companion object {
        private const val PACKAGE = "0"
        private const val PROCESS = "1"
        private const val BETWEEN = "#"
        private const val INSIDE = ";"
        private val PROCESS_NAME = Regex("""[\w.:\-]+""")

        val EMPTY = NameTypeList(emptyList(), emptyList(), isReadable = true)

        fun parse(value: String): NameTypeList {
            val entries = ArrayList<Entry>()
            val broken = ArrayList<String>()
            var isReadable = true
            // Пустые записи в конце механизм не замечает, а в начале и в середине на них обрывается.
            for (text in value.split(BETWEEN).dropLastWhile { it.isEmpty() }) {
                val fields = text.split(INSIDE)
                val name = fields[0]
                val type = fields.getOrNull(1).orEmpty()
                if (type.isEmpty() && fields.drop(1).all { it.isEmpty() }) isReadable = false
                when {
                    text.isEmpty() -> Unit
                    // Понятно, что имелось в виду, не хватает только типа.
                    type.isEmpty() && PackageName.parse(name) != null -> entries += packageEntry(name)
                    type.isEmpty() || !isName(name, type) -> broken += text
                    else -> entries += Entry(name, type, text)
                }
            }
            return NameTypeList(entries, broken, isReadable)
        }

        fun of(packages: Collection<String>): NameTypeList = EMPTY.with(packages, emptySet())

        private fun isName(name: String, type: String) = if (type == PACKAGE) PackageName.parse(name) != null else PROCESS_NAME.matches(name)

        private fun packageEntry(name: String) = Entry(name, PACKAGE, PackageName.of(name).value + INSIDE + PACKAGE)
    }
}
