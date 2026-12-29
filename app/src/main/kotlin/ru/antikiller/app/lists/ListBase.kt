package ru.antikiller.app.lists

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.killers.SettingsTable

@Serializable
data class SettingAddress(val table: SettingsTable, val key: String)

/** Элементы XML-файла с одним и тем же именем. */
@Serializable
data class XmlItems(val file: String, val tag: String)

/** Список исключений фирменного механизма: где лежит и как записан. */
@Serializable
sealed interface VendorList {
    val id: String

    /** Приложение, которое по нему работает. */
    val packageName: String
    val title: Localized
    val text: Localized
}

/** Настройка вида `имя;тип#имя;тип`, где тип `0` это пакет, а `1` процесс. Единственный формат, который можно менять. */
@Serializable
@SerialName("name-type")
data class NameTypeSpec(
    override val id: String,
    @SerialName("package") override val packageName: String,
    override val title: Localized,
    override val text: Localized,
    val setting: SettingAddress,
    /** Что действует, пока настройка не задана. Заданный список заменяет это целиком. */
    val builtIn: List<String>,
    /** Файл прошивки, который дополняет вшитый список. */
    val builtInFrom: XmlItems? = null,
) : VendorList

/** Значение в выводе команды. */
@Serializable
@SerialName("dump")
data class DumpSpec(
    override val id: String,
    @SerialName("package") override val packageName: String,
    override val title: Localized,
    override val text: Localized,
    val read: String,
    val key: String,
    /** Список меняется на экране самого приложения. */
    @SerialName("editedInApp") val isEditedInApp: Boolean = false,
) : VendorList

/** Файл прошивки. */
@Serializable
@SerialName("xml")
data class XmlSpec(
    override val id: String,
    @SerialName("package") override val packageName: String,
    override val title: Localized,
    override val text: Localized,
    val file: String,
    /** Элементы с именами пакетов и с именами процессов. */
    val packages: String,
    val processes: String,
) : VendorList

/** Что стоит знать об исключениях батареи на телефоне с этим приложением. */
@Serializable
data class BatteryNote(@SerialName("package") val packageName: String, val text: Localized)

/** Экран прошивки, где владелец сам разрешает приложениям запускаться и работать в фоне. */
@Serializable
data class VendorScreen(@SerialName("package") val packageName: String, val activity: String)

@Serializable
data class ListBase(val lists: List<VendorList>, val batteryNotes: List<BatteryNote>, val screens: List<VendorScreen>) {
    companion object {
        private val JSON = Json {
            ignoreUnknownKeys = true
            classDiscriminator = "format"
        }

        fun parse(text: String): ListBase = JSON.decodeFromString<ListBase>(text).also { base ->
            require(base.lists.distinctBy { it.id }.size == base.lists.size) { "duplicate lists" }
        }
    }
}
