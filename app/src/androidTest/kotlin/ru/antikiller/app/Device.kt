package ru.antikiller.app

import android.app.Application
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import kotlin.concurrent.thread

internal val instrumentation get() = InstrumentationRegistry.getInstrumentation()
internal val app: Application get() = instrumentation.targetContext.applicationContext as Application
internal val device: UiDevice get() = UiDevice.getInstance(instrumentation)

/** Команда от имени shell средствами самого теста, в обход проверяемого кода. */
internal fun testShell(command: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .use { it.readBytes().decodeToString() }

/** Пока выполняется [block], отвечает «Всегда разрешать» на системные запросы отладки, как это сделал бы владелец. */
internal fun <T> allowingDebugging(block: () -> T): T {
    val stop = AtomicBoolean(false)
    val clicker = thread(name = "allow-debugging") {
        while (!stop.get()) {
            runCatching {
                val confirm = device.findObject(By.res("android", "button1").text(Pattern.compile("(?i)allow|ok")))
                if (confirm != null) {
                    device.findObject(By.checkable(true).checked(false))?.click()
                    confirm.click()
                }
            }
            Thread.sleep(500)
        }
    }
    try {
        return block()
    } finally {
        stop.set(true)
        clicker.join()
    }
}

/**
 * Закрывает окно «… не отвечает» от перегруженной системы эмулятора. Если не отвечает сам
 * AntiKiller, окно остаётся, и тест падает.
 */
internal fun closeForeignError(): Boolean {
    val title = device.findObject(By.res("android:id/alertTitle"))?.text ?: return false
    if (app.getString(R.string.app_name) in title) return false
    val wait = device.findObject(By.res("android:id/aerr_wait")) ?: return false
    wait.click()
    // Пока окно закрывается, нажатия достаются ему.
    device.wait(Until.gone(By.res("android:id/aerr_wait")), 30_000)
    device.waitForIdle()
    return true
}

/** Появилось ли [target] на экране. Чужие окна об ошибке ожиданию не мешают. */
internal fun appears(target: BySelector, timeoutMs: Long): Boolean {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (!device.wait(Until.hasObject(target), 1_000)) {
        if (SystemClock.uptimeMillis() > deadline) return false
        closeForeignError()
    }
    return true
}
