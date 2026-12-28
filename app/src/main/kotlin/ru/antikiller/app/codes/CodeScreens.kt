package ru.antikiller.app.codes

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import ru.antikiller.analyzer.codes.CodeIntent
import ru.antikiller.analyzer.codes.ExtraKind

/**
 * Экраны, которые открывают коды. Если код только открывает экран, набирать его незачем: тот же
 * экран можно открыть таким же намерением, какое отправила бы программа.
 */
class CodeScreens(private val context: Context) {

    /** @return намерение с точным адресом или null, если экрана нет или другим приложениям он закрыт */
    fun find(opens: CodeIntent): Intent? {
        val intent = intent(opens)
        val flags = if (opens.className == null) PackageManager.MATCH_DEFAULT_ONLY else 0
        val screen = context.packageManager.resolveActivity(intent, flags)?.activityInfo ?: return null
        // Подходит несколько приложений: Android показал бы выбор, а код открывает что-то одно.
        if (opens.className == null && screen.packageName == "android") return null
        val permission = screen.permission
        val isAllowed = permission == null || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        if (!screen.exported || !isAllowed) return null
        return intent.setClassName(screen.packageName, screen.name)
    }

    private fun intent(opens: CodeIntent) = Intent(opens.action, opens.data?.let(Uri::parse)).apply {
        val packageName = opens.packageName
        val className = opens.className
        if (packageName != null && className != null) setClassName(packageName, className) else setPackage(packageName)
        opens.categories.forEach(::addCategory)
        flags = opens.flags and GRANTS.inv() or Intent.FLAG_ACTIVITY_NEW_TASK
        for ((name, kind, value) in opens.extras) when (kind) {
            ExtraKind.TEXT -> putExtra(name, value)
            ExtraKind.INT -> putExtra(name, value!!.toInt())
            ExtraKind.LONG -> putExtra(name, value!!.toLong())
            ExtraKind.BOOLEAN -> putExtra(name, value!!.toBoolean())
        }
    }

    private companion object {
        /** Права на файлы той программы AntiKiller передать не может. */
        const val GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    }
}
