package ru.antikiller.analyzer.killers

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.antikiller.analyzer.Localized

/** Насколько можно отключать. */
@Serializable
enum class DisableLevel {
    /** А: отключение предлагается. */
    @SerialName("A") RECOMMENDED,

    /** Б: только по одному, с предупреждением о последствиях. */
    @SerialName("B") CAREFUL,

    /** В: не отключать, предложить настройки. */
    @SerialName("C") KEEP,
}

/** Таблица настроек Android. */
@Serializable
enum class SettingsTable {
    @SerialName("global") GLOBAL,
    @SerialName("system") SYSTEM,
    @SerialName("secure") SECURE;

    /** Как таблица называется в команде `settings`. */
    val command get() = name.lowercase()
}

/** Настройка и её значения: с одним механизм выключен, с другим включён. */
@Serializable
data class SwitchSetting(val table: SettingsTable, val key: String, val off: String, val on: String)

/** Где прочитать, работает ли механизм. */
@Serializable
data class SwitchCheck(
    val read: String,
    /** Имя значения в выводе; `null`: весь вывод это ответ. */
    val key: String? = null,
)

/** Команда, которая выключает часть механизма, обратная ей и проверка, была ли эта часть включена. */
@Serializable
data class SwitchCommand(val off: String, val on: String, val check: SwitchCheck)

/**
 * Механизм, который работает отдельно от пакета. Сначала выключается он, потом пакет: пакет здесь
 * лишь экран с переключателем.
 */
@Serializable
data class KillerSwitch(
    /** Имя системной службы, как в `service check`. */
    val service: String,
    /** Вывод этих команд сохраняется до изменений. */
    val backup: List<String> = emptyList(),
    val settings: List<SwitchSetting> = emptyList(),
    val commands: List<SwitchCommand> = emptyList(),
    val checks: List<SwitchCheck> = emptyList(),
    /** Команды только для чтения, по ответам которых видно, что ещё служба умеет. Идут в отчёт о прошивке. */
    val study: List<String> = emptyList(),
)

/** Свойство системы, которым управляет сам киллер. Менять его может только root. */
@Serializable
data class KillerProperty(val name: String, val default: String, val title: Localized)

@Serializable
data class KillerSignature(
    @SerialName("package") val packageName: String,
    val name: Localized,
    /** На каких телефонах встречается. */
    val phones: Localized,
    val does: Localized,
    val level: DisableLevel,
    /** Что пропадёт или может сломаться. `null`: ничего нужного. */
    val loss: Localized? = null,
    /** Проверено на настоящем телефоне, а не взято из открытых списков. */
    val verified: Boolean = false,
    /** Имена, которыми он подписывается в журнале завершений. */
    val logNames: List<String> = emptyList(),
    val properties: List<KillerProperty> = emptyList(),
    @SerialName("switch") val switchOff: KillerSwitch? = null,
    /** Адрес его собственного экрана (action), если он известен. */
    val screens: List<String> = emptyList(),
)

/** База известных киллеров и список того, что отключать нельзя никогда. */
@Serializable
data class KillerBase(
    val killers: List<KillerSignature>,
    /** Имена пакетов; `*` в конце означает любое продолжение. */
    @SerialName("protected") val protectedPackages: List<String>,
) {
    private val byPackage by lazy { killers.associateBy { it.packageName } }

    fun find(packageName: String): KillerSignature? = byPackage[packageName]

    /** Запрещено ли отключение самим списком: системная часть или уровень В. */
    fun isProtected(packageName: String): Boolean =
        find(packageName)?.level == DisableLevel.KEEP || protectedPackages.any { rule ->
            if (rule.endsWith("*")) packageName.startsWith(rule.dropLast(1)) else packageName == rule
        }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        fun parse(text: String): KillerBase = JSON.decodeFromString<KillerBase>(text).also { base ->
            require(base.byPackage.size == base.killers.size) { "duplicate packages" }
        }
    }
}
