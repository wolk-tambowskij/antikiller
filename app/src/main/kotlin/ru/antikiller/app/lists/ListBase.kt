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

    /** Известно, как этот список записать. */
    val isEditable: Boolean get() = false

    /** Прошивка время от времени составляет список заново, поэтому сделанное здесь нужно помнить. */
    val isForgetful: Boolean get() = false

    /** С какой версии Android он есть. */
    val minSdk: Int get() = 0

    /** Настройка, где хранится список владельца. */
    val setting: SettingAddress? get() = null
}

/** Настройка вида `имя;тип#имя;тип`, где тип `0` это пакет, а `1` процесс. */
@Serializable
@SerialName("name-type")
data class NameTypeSpec(
    override val id: String,
    @SerialName("package") override val packageName: String,
    override val title: Localized,
    override val text: Localized,
    override val setting: SettingAddress,
    /** Что действует, пока настройка не задана. Заданный список заменяет это целиком. */
    val builtIn: List<String>,
    /** Файл прошивки, который дополняет вшитый список. */
    val builtInFrom: XmlItems? = null,
) : VendorList {
    override val isEditable get() = true
}

/** Настройка, где имена пакетов стоят через запятую. */
@Serializable
@SerialName("names")
data class NamesSpec(
    override val id: String,
    @SerialName("package") override val packageName: String,
    override val title: Localized,
    override val text: Localized,
    override val setting: SettingAddress,
) : VendorList {
    override val isEditable get() = true
    override val isForgetful get() = true
}

/** Операция `appops`: у отмеченных приложений один режим, у остальных другой. */
@Serializable
@SerialName("app-op")
data class AppOpSpec(
    override val id: String,
    @SerialName("package") override val packageName: String,
    override val title: Localized,
    override val text: Localized,
    /** Имя операции Android или номер, если её добавила прошивка. */
    val operation: String,
    /** Операция прошивки, которая повторяет первую на её экране. Есть не во всех версиях. */
    val mirror: String? = null,
    val selected: String,
    val other: String,
    /** Режим задаётся всему uid, а не пакету. */
    @SerialName("forUid") val isForUid: Boolean = false,
    /** Приложения для такой и более старой версии Android отмечены, пока режим не задан. */
    val selectedUpTo: Int = 0,
    override val minSdk: Int = 0,
) : VendorList {
    override val isEditable get() = true
}

/**
 * Как записать список, который служба держит в памяти. Код для вызова берётся из приложения этой же
 * службы на телефоне, поэтому метод вызывается по имени, а его номер угадывать не нужно.
 */
@Serializable
data class ServiceWrite(
    val service: String,
    @SerialName("interface") val type: String,
    /** Метод, который принимает весь список целиком. */
    val method: String,
    /** Команда, которая умеет только добавлять: запасной путь, если метод закрыт. */
    val add: String,
    /** Список системных приложений в том же выводе. Служба могла записать добавленное и туда. */
    val system: String,
)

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
    val write: ServiceWrite? = null,
    /** Список меняется на экране самого приложения. */
    @SerialName("editedInApp") val isEditedInApp: Boolean = false,
) : VendorList {
    override val isEditable get() = write != null
    override val isForgetful get() = write != null
}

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
