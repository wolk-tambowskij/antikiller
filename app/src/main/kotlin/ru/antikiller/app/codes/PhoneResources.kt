package ru.antikiller.app.codes

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import ru.antikiller.analyzer.apk.AppResources
import java.util.Locale

/** Строки чужого приложения глазами системы: с учётом частей APK и наложений прошивки. */
class PhoneResources(context: Context, packageName: String) : AppResources {

    private val app: Context? = try {
        context.createPackageContext(packageName, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
    private val byLanguage = HashMap<String, Resources>()

    override fun stringArray(id: Int): List<String>? = orNull { app?.resources?.getStringArray(id)?.toList() }

    override fun string(id: Int, language: String): String? {
        val text = text(id, language)
        // Нет русского перевода: система молча отдаёт строку по умолчанию.
        return if (language == "ru" && text == text(id, "en")) null else text
    }

    private fun text(id: Int, language: String): String? = orNull {
        val context = app ?: return@orNull null
        byLanguage.getOrPut(language) {
            context.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(language)) }).resources
        }.getText(id).toString()
    }

    private fun <T> orNull(read: () -> T?): T? = try {
        read()
    } catch (_: Resources.NotFoundException) {
        null
    }
}
