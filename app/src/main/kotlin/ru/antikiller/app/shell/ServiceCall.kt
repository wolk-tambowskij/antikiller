package ru.antikiller.app.shell

import android.annotation.SuppressLint
import android.os.IBinder
import androidx.annotation.Keep
import dalvik.system.PathClassLoader
import java.lang.reflect.InvocationTargetException
import kotlin.system.exitProcess

/**
 * Передаёт список имён методу фирменной службы. Как и [ProcessLimitReset], запускается через
 * `app_process` от имени shell. Код интерфейса берётся из приложения этой службы: в нём верные номера
 * методов именно для этой прошивки.
 *
 * Аргументы: служба, интерфейс, метод, файл приложения, имена.
 */
@Keep
object ServiceCall {
    private const val HEAD = 4

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    @JvmStatic
    fun main(args: Array<String>) {
        val (service, type, method, apk) = args
        try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, service)
                ?: throw ClassNotFoundException("no service $service")
            val classes = PathClassLoader(apk, ServiceCall::class.java.classLoader)
            val proxy = classes.loadClass("$type\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            classes.loadClass(type).getMethod(method, List::class.java).invoke(proxy, args.drop(HEAD))
            println("$method: done")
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
