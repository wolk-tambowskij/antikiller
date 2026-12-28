package ru.antikiller.app.shell

import android.annotation.SuppressLint
import android.app.ActivityManager
import androidx.annotation.Keep
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess

/**
 * Снимает лимит фоновых процессов. Это отдельная программа: её запускает shell через `app_process`,
 * потому что команды `am` для лимита нет, а у приложения нет нужного разрешения.
 */
@Keep
object ProcessLimitReset {
    /** Это же значение записывают настройки при выборе «Стандартное ограничение». */
    private const val NO_LIMIT = -1

    @SuppressLint("PrivateApi", "BlockedPrivateApi")
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val manager = ActivityManager::class.java.getMethod("getService").invoke(null)
            val methods = Class.forName("android.app.IActivityManager")
            methods.getMethod("setProcessLimit", Int::class.javaPrimitiveType).invoke(manager, NO_LIMIT)
            println("getProcessLimit: ${methods.getMethod("getProcessLimit").invoke(manager)}")
        } catch (e: InvocationTargetException) {
            fail(e.targetException)
        } catch (e: ReflectiveOperationException) {
            fail(e)
        }
    }

    private fun fail(error: Throwable): Nothing {
        println(error)
        exitProcess(1)
    }
}
