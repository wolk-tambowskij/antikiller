package ru.antikiller.analyzer

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Уровни по возрастанию: из двух оценок побеждает большая. */
@Serializable
enum class Risk {
    @SerialName("view") VIEW,
    @SerialName("unverified") UNVERIFIED,
    @SerialName("settings") CHANGES_SETTINGS,
    @SerialName("danger") DANGER,
}

enum class SignalKind(val risk: Risk) {
    FACTORY_RESET(Risk.DANGER),
    DATA_WIPE(Risk.DANGER),
    NVRAM_WRITE(Risk.DANGER),
    PROPERTY_SET(Risk.CHANGES_SETTINGS),
    SETTING_PUT(Risk.CHANGES_SETTINGS),
    SYSTEM_FILE_WRITE(Risk.CHANGES_SETTINGS),
    REBOOT(Risk.CHANGES_SETTINGS),
    CHARGING(Risk.CHANGES_SETTINGS),
    RADIO(Risk.CHANGES_SETTINGS),
    COMPONENT_STATE(Risk.CHANGES_SETTINGS),
    SHELL_COMMAND(Risk.UNVERIFIED),
    NATIVE_CODE(Risk.UNVERIFIED),
    HIDDEN_CALL(Risk.UNVERIFIED),
}

/** Опасный признак и место, где он найден. */
@Serializable
data class Signal(
    val kind: SignalKind,
    /** Класс, в котором найден признак, без пакета. */
    val where: String,
    /** Что именно нашлось: имя метода, строка, имя свойства. */
    val what: String,
    /** Сколько переходов между классами отделяет признак от обработчика кода. */
    val hops: Int = 0,
)
