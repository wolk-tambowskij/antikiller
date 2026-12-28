package ru.antikiller.app.connection

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Права пользователя shell, без которых часть функций не сработает. */
object ShellRights {
    private const val SHELL_PACKAGE = "com.android.shell"
    private val REQUIRED = listOf(
        "android.permission.GRANT_RUNTIME_PERMISSIONS",
        "android.permission.WRITE_SECURE_SETTINGS",
        "android.permission.CHANGE_COMPONENT_ENABLED_STATE",
        "android.permission.DELETE_PACKAGES",
        "android.permission.SET_PROCESS_LIMIT",
        "android.permission.DUMP",
    )

    /** Чего прошивка лишила shell. Пусто: права на месте. */
    fun missing(context: Context): List<String> = REQUIRED.filter {
        context.packageManager.checkPermission(it, SHELL_PACKAGE) != PackageManager.PERMISSION_GRANTED
    }
}

@Serializable
data class FirmwareHint(
    val brands: List<String>,
    /** Откуда совет; `null`: собственное наблюдение. */
    val source: String? = null,
    /** Проверен ли совет на настоящем телефоне. */
    val verified: Boolean = false,
    val ru: String,
    val en: String,
) {
    fun text(language: String): String = if (language == "ru") ru else en
}

@Serializable
data class FirmwareHints(val hints: List<FirmwareHint>) {
    fun find(brand: String, manufacturer: String): FirmwareHint? {
        val names = setOf(brand.lowercase(), manufacturer.lowercase())
        return hints.firstOrNull { hint -> hint.brands.any(names::contains) }
    }

    companion object {
        const val ASSET = "firmware_hints.json"
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): FirmwareHints = json.decodeFromString(text)

        fun forThisPhone(context: Context): FirmwareHint? =
            parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }).find(Build.BRAND, Build.MANUFACTURER)
    }
}
