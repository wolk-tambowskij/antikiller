package ru.antikiller.app.killers

import android.annotation.SuppressLint
import android.app.ActivityManager

/** Только для проверок: ставит лимит фоновых процессов так же незаметно, как прошивка эталонного телефона. */
object SetProcessLimit {
    @SuppressLint("PrivateApi", "BlockedPrivateApi")
    @JvmStatic
    fun main(args: Array<String>) {
        val manager = ActivityManager::class.java.getMethod("getService").invoke(null)
        Class.forName("android.app.IActivityManager").getMethod("setProcessLimit", Int::class.javaPrimitiveType).invoke(manager, args[0].toInt())
    }
}
