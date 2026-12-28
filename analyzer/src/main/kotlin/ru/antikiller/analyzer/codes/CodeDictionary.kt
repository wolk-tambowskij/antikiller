package ru.antikiller.analyzer.codes

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.Risk

/** Описания кодов, проверенные вручную. Ключ: пакет и код. */
@Serializable
class CodeDictionary(private val entries: List<Entry>) {

    @Serializable
    data class Entry(
        /** Пакет или `*` для кодов, которые есть на любом телефоне. */
        val packageName: String,
        val codes: List<String>,
        /** Версия приложения, для которой запись проверена. null: проверка разбором не делалась. */
        val versionCode: Long? = null,
        val risk: Risk,
        val name: Localized,
        val description: Localized,
        /** Что случится с данными и можно ли это отменить: текст предупреждения перед передачей в звонилку. */
        val warning: Localized? = null,
    )

    private val index by lazy { entries.flatMap { entry -> entry.codes.map { (entry.packageName to it) to entry } }.toMap() }

    val all: List<Entry> get() = entries

    fun find(packageName: String, code: String): Entry? = index[packageName to code]

    companion object {
        const val ANY_PACKAGE = "*"
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): CodeDictionary = json.decodeFromString(text)
    }
}
