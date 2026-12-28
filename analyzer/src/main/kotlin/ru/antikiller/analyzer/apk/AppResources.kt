package ru.antikiller.analyzer.apk

import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.value.Entry
import com.reandroid.arsc.value.ValueType
import ru.antikiller.analyzer.Localized
import java.io.ByteArrayInputStream

/**
 * Строки ресурсов приложения. На телефоне их отдаёт система (с учётом наложений и частей APK),
 * в тестах и для файлов, полученных через ADB, разбирается `resources.arsc`.
 */
interface AppResources {
    fun stringArray(id: Int): List<String>?

    /** Строка на языке [language] (`ru`, `en`) или null, если именно такого перевода нет. */
    fun string(id: Int, language: String): String?

    /** Строка на обоих языках; недостающий перевод заменяется другим языком. */
    fun localized(id: Int): Localized? {
        val en = string(id, "en")
        val ru = string(id, "ru")
        return Localized(ru ?: en ?: return null, en ?: ru ?: return null)
    }

    object None : AppResources {
        override fun stringArray(id: Int): List<String>? = null
        override fun string(id: Int, language: String): String? = null
    }
}

class ArscResources(private val apk: ApkArchive) : AppResources {

    private val table: TableBlock? by lazy {
        apk.read("resources.arsc")?.let { bytes -> runCatching { TableBlock.load(ByteArrayInputStream(bytes)) }.getOrNull() }
    }

    override fun stringArray(id: Int): List<String>? {
        val entry = entries(id).firstOrNull { it.resConfig.isDefault } ?: entries(id).firstOrNull() ?: return null
        val map = entry.resTableMapEntry ?: return null
        return buildList {
            map.iterator().forEachRemaining { item ->
                val text = if (item.valueType == ValueType.REFERENCE) string(item.data, "") else item.valueAsString
                add(text ?: item.data.toString())
            }
        }
    }

    override fun string(id: Int, language: String): String? {
        val candidates = entries(id)
        val entry = candidates.firstOrNull { it.resConfig.language.orEmpty() == language && it.resConfig.region.isNullOrEmpty() }
            // Язык по умолчанию в прошивках почти всегда английский.
            ?: candidates.firstOrNull { language != "ru" && it.resConfig.isDefault }
            ?: return null
        val value = entry.resValue ?: return null
        return if (value.valueType == ValueType.REFERENCE) string(value.data, language) else value.valueAsString
    }

    private fun entries(id: Int): List<Entry> {
        val resource = table?.getResource(id) ?: return emptyList()
        return buildList { resource.iterator(true).forEachRemaining { add(it) } }
    }
}
