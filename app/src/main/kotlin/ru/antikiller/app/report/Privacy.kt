package ru.antikiller.app.report

/**
 * Убирает из текста личное: имена приложений, которые владелец поставил сам, адреса и длинные номера.
 * Набор установленных приложений говорит о человеке, а не о прошивке.
 */
class Privacy(
    /** Приложения, установленные владельцем. */
    private val own: Set<String>,
    /** Что написать вместо имени. */
    private val mask: String,
) {
    fun clean(text: String): String = PACKAGE.replace(text.replace(EMAIL, HIDDEN).replace(MAC, HIDDEN).replace(NUMBER, HIDDEN)) { match ->
        if (isOwn(match.value)) mask else match.value
    }

    /** Имя приложения, класс в нём или его дополнительный процесс. */
    private fun isOwn(name: String): Boolean {
        var end = name.length
        while (end > 0) {
            if (name.substring(0, end) in own) return true
            end = name.lastIndexOf('.', end - 1)
        }
        return false
    }

    private companion object {
        const val HIDDEN = "…"
        val PACKAGE = Regex("""[A-Za-z]\w*(?:\.\w+)+""")
        val EMAIL = Regex("""[\w.+-]+@[\w-]+(?:\.[\w-]+)+""")
        val MAC = Regex("""\b[0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5}\b""")

        /** IMEI, серийные номера карт. Время в миллисекундах короче. */
        val NUMBER = Regex("""\b\d{14,}\b""")
    }
}
