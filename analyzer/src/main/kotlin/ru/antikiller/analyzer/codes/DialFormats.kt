package ru.antikiller.analyzer.codes

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Как набрать код. */
data class DialString(
    val text: String,
    /** Проверено ли, что телефоны этого производителя понимают такой набор. */
    val isConfirmed: Boolean,
)

/** Обвязка кода зависит от action приёмника: `*#*#код#*#*` у стандартного, у производителей бывает своя. */
@Serializable
class DialFormats(private val formats: List<Format>) {

    @Serializable
    data class Format(val action: String, val template: String, val isConfirmed: Boolean = true)

    /** @return null, если способ набора для этого action не известен */
    fun dial(code: FoundCode): DialString? {
        if (code.source == CodeSource.DIALER || code.source == CodeSource.STANDARD) return DialString(code.code, true)
        val format = formats.firstOrNull { it.action == code.action } ?: return null
        return DialString(format.template.replace("{code}", code.code), format.isConfirmed)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): DialFormats = json.decodeFromString(text)
    }
}
