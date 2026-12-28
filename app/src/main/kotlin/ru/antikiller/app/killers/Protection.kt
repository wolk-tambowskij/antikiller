package ru.antikiller.app.killers

import ru.antikiller.analyzer.killers.KillerBase
import java.util.concurrent.atomic.AtomicBoolean

/** Что отключать нельзя ни при каких условиях. */
class Protection(
    private val base: KillerBase,
    /** Приложения, без которых телефоном нельзя пользоваться: лаунчер, клавиатура, «Телефон», SMS, WebView и мы сами. */
    private val inUse: () -> Set<String>,
) {
    fun isProtected(packageName: String): Boolean = base.isProtected(packageName) || packageName in inUse()
}

enum class DisableWay {
    /** `pm disable-user`: приложение на месте, но не запускается. */
    DISABLE,

    /** `pm uninstall -k --user`: приложения нет у пользователя, но файл остаётся в системе. */
    REMOVE,
}

/**
 * Согласие владельца на одно отключение одного приложения. Создаётся только кнопкой в окне, где
 * написано, что пропадёт. Действует один раз.
 */
class DisableConsent private constructor(private val packageName: String, private val way: DisableWay) {
    private val isUsed = AtomicBoolean()

    internal fun use(packageName: String, way: DisableWay): Boolean =
        this.packageName == packageName && this.way == way && isUsed.compareAndSet(false, true)

    companion object {
        fun givenByOwner(packageName: String, way: DisableWay) = DisableConsent(packageName, way)
    }
}
