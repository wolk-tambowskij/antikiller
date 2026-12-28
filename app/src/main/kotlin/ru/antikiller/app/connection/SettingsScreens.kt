package ru.antikiller.app.connection

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/** Экраны настроек Android, которые открывает мастер. */
object SettingsScreens {
    fun aboutPhone(context: Context) = open(context, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))

    fun wifi(context: Context) = open(context, Intent(Settings.ACTION_WIFI_SETTINGS))

    /** «Для разработчиков» с подсвеченной строкой «Отладка по Wi-Fi», если прошивка это умеет. */
    fun wirelessDebugging(context: Context) = open(context, developerOptions(highlight = "toggle_adb_wireless"))

    /** «Для разработчиков» с подсвеченной строкой «Лимит фоновых процессов». */
    fun processLimit(context: Context) = open(context, developerOptions(highlight = "app_process_limit"))

    fun app(context: Context, packageName: String) =
        open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    /** Собственный экран приложения. @return false, если открыть его нельзя */
    fun own(context: Context, action: String): Boolean = tryOpen(context, Intent(action))

    /** Экран прошивки по его адресу. @return false, если открыть его нельзя */
    fun screen(context: Context, packageName: String, activity: String): Boolean =
        tryOpen(context, Intent().setComponent(ComponentName(packageName, activity)))

    private fun tryOpen(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun notifications(context: Context) = open(
        context,
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )

    private fun developerOptions(highlight: String): Intent {
        val arguments = Bundle().apply { putString(FRAGMENT_KEY, highlight) }
        return Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(FRAGMENT_KEY, highlight)
            .putExtra(":settings:show_fragment_args", arguments)
    }

    private fun open(context: Context, intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private const val FRAGMENT_KEY = ":settings:fragment_args_key"
}
