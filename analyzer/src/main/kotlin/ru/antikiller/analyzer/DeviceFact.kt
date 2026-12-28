package ru.antikiller.analyzer

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Свойство телефона, от которого зависит поведение программы. */
@Serializable
sealed interface DeviceFact {
    /** Системное свойство, `getprop name`. */
    @Serializable
    @SerialName("property")
    data class Property(val name: String) : DeviceFact

    /** Поле `android.os.Build`, например `BRAND`. */
    @Serializable
    @SerialName("build")
    data class Build(val field: String) : DeviceFact

    /** Установлено ли приложение. Значения: `true` и `false`. */
    @Serializable
    @SerialName("installed")
    data class Installed(val packageName: String) : DeviceFact
}

/** Настоящие значения с этого телефона. */
interface Device {
    /** Значение свойства или null, если оно не задано. */
    fun property(name: String): String?

    /**
     * Можно ли верить ответу [property] «не задано». Часть свойств Android скрывает от приложений,
     * и тогда выводы о коде остаются непроверенными.
     */
    fun isReadable(property: String): Boolean = true

    /** Значение поля `android.os.Build` или null, если такого поля нет. */
    fun build(field: String): String?

    fun isInstalled(packageName: String): Boolean

    /** Нынешнее значение или null, если его нет. */
    fun value(fact: DeviceFact): String? = when (fact) {
        is DeviceFact.Property -> property(fact.name)?.takeIf { it.isNotEmpty() }
        is DeviceFact.Build -> build(fact.field)
        is DeviceFact.Installed -> isInstalled(fact.packageName).toString()
    }

    fun isReadable(fact: DeviceFact) =
        fact !is DeviceFact.Property || !property(fact.name).isNullOrEmpty() || isReadable(fact.name)
}

/** Что программа узнала о телефоне. Пока это не изменилось, разбор можно не повторять. */
@Serializable
data class KnownFact(val fact: DeviceFact, val value: String?, val isReadable: Boolean = true) {
    fun isSameOn(device: Device) = device.value(fact) == value && device.isReadable(fact) == isReadable
}

/** Условие, при котором код работал бы: чего не хватает или что должно быть другим. */
@Serializable
data class Condition(
    val fact: DeviceFact,
    /** Нужное значение или null, если подходит любое, кроме нынешнего. */
    val required: String?,
    /** Нынешнее значение или null, если свойство не задано. */
    val actual: String?,
    /** false: Android скрывает значение от приложения, поэтому неизвестно, выполнено ли условие. */
    val isReadable: Boolean = true,
)
