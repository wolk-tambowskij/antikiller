package ru.antikiller.app.killers

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.provider.Settings

/** Экраны настроек самих приложений. «Сведения о приложении» сюда не относятся: там настраивать нечего. */
class OwnScreens(private val context: Context) {
    private val packages: PackageManager = context.packageManager

    /**
     * Есть ли экран у приложения, в том числе отключённого или удалённого для пользователя. Открыть его
     * можно, только пока приложение включено.
     *
     * @param known адреса его экрана (action) из базы
     * @return null, если своих настроек у приложения нет
     */
    fun find(packageName: String, state: PackageState, known: List<String> = emptyList()): ComponentName? {
        val flags = if (state == PackageState.ENABLED) 0 else EVEN_OFF
        fun screens(intent: Intent) = packages.queryIntentActivities(Intent(intent).setPackage(packageName), flags).map { it.activityInfo }
        val own = (known.map(::Intent) + ENTRIES + LAUNCHER).firstNotNullOfOrNull { screens(it).firstOrNull(::isOpen) }
        if (own != null) return ComponentName(own.packageName, own.name)
        // Экран есть, но для других закрыт: ближе всего к нему настройки телефона, где он и показан.
        return if (known.any { screens(Intent(it)).isNotEmpty() }) Intent(Settings.ACTION_SETTINGS).resolveActivity(packages) else null
    }

    private fun isOpen(screen: ActivityInfo): Boolean =
        screen.exported && (screen.permission == null || context.checkSelfPermission(screen.permission) == PackageManager.PERMISSION_GRANTED)

    private companion object {
        const val EVEN_OFF = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES

        /** Так приложения добавляют свою строку в настройки телефона или называют экран настроек. */
        val ENTRIES = listOf(
            "com.android.settings.action.IA_SETTINGS", "com.android.settings.action.EXTRA_SETTINGS",
            "com.android.settings.MANUFACTURER_APPLICATION_SETTING", Intent.ACTION_APPLICATION_PREFERENCES,
        ).map(::Intent)
        val LAUNCHER = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    }
}
