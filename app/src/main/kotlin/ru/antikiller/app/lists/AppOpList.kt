package ru.antikiller.app.lists

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.changeState

/**
 * @param targetSdk для какой версии Android сделано приложение: от этого зависит, что значит обычный режим
 * @param isOpenable у приложения есть значок: остальные сам владелец не открывает
 */
data class AppMode(val mode: String, val targetSdk: Int, val isOpenable: Boolean = true)

fun interface AppModes {
    /** Режим операции у каждого приложения; `null`: такой операции на телефоне нет или спросить о ней нельзя. */
    fun read(operation: String): Map<String, AppMode>?
}

/** Приложения, которым разрешена одна и та же операция. */
class AppOpList(private val shell: ShellExecutor, private val user: Int, private val spec: AppOpSpec, private val modes: AppModes) : EditableList {

    override suspend fun read(): ListContent? =
        modes.read(spec.operation)?.filterValues(::isSelected)?.let { ListContent(it.keys) } ?: if (spec.isForUid) null else ask()

    /** До Android 11 спрашивать о чужих приложениях разрешено только shell. Режимы, заданные всему uid, эта команда не показывает. */
    private suspend fun ask(): ListContent? {
        val result = shell.run(ShellCommand.read("cmd appops query-op --user $user ${spec.operation} ${spec.selected}"))
        if (result.exitCode != 0 || "Error" in result.allOutput) return null
        return ListContent(result.stdout.lines().map { it.trim() }.filter { PackageName.parse(it) != null }.toSet())
    }

    override suspend fun change(added: Set<String>, removed: Set<String>): ListContent? {
        val mirror = spec.mirror?.takeIf { modes.read(it) != null }
        for (operation in listOfNotNull(spec.operation, mirror)) {
            added.forEach { set(it, operation, spec.selected) }
            removed.forEach { set(it, operation, spec.other) }
        }
        return read()
    }

    private suspend fun set(packageName: String, operation: String, mode: String) {
        val target = if (spec.isForUid) "--uid ${PackageName.of(packageName)}" else "${PackageName.of(packageName)}"
        shell.changeState("cmd appops set --user $user $target $operation $mode")
    }

    private fun isSelected(app: AppMode) = if (app.mode == PhoneModes.DEFAULT) app.isOpenable && app.targetSdk <= spec.selectedUpTo else app.mode == spec.selected
}

/** Спрашивает сам Android: так режимы всех приложений читаются сразу и подключение для этого не нужно. */
class PhoneModes(context: Context) : AppModes {
    private val packages: PackageManager = context.packageManager
    private val manager = context.getSystemService(AppOpsManager::class.java)

    override fun read(operation: String): Map<String, AppMode>? {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return try {
            val check = if (operation.all { it.isDigit() }) byNumber(operation.toInt()) else byName(operation)
            val openable = packages.queryIntentActivities(launcher, PackageManager.MATCH_DISABLED_COMPONENTS).mapTo(HashSet()) { it.activityInfo.packageName }
            packages.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
                .associate { it.packageName to AppMode(MODES.getOrElse(check(it)) { DEFAULT }, it.targetSdkVersion, it.packageName in openable) }
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    /** В SDK 36 этот метод помечен устаревшим, но работает на всех версиях начиная с Android 10. */
    @Suppress("DEPRECATION")
    private fun byName(operation: String): (ApplicationInfo) -> Int {
        val name = "android:" + operation.lowercase()
        return { app ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw IllegalArgumentException("too old")
            manager.unsafeCheckOpNoThrow(name, app.uid, app.packageName)
        }
    }

    /** Операции прошивок имён не имеют, а по номеру Android отвечает только этому методу. */
    private fun byNumber(operation: Int): (ApplicationInfo) -> Int {
        val number = Int::class.javaPrimitiveType
        val method = AppOpsManager::class.java.getMethod("checkOpNoThrow", number, number, String::class.java)
        return { app -> method.invoke(manager, operation, app.uid, app.packageName) as Int }
    }

    companion object {
        const val DEFAULT = "default"
        private val MODES = listOf("allow", "ignore", "deny", DEFAULT, "foreground")
    }
}
