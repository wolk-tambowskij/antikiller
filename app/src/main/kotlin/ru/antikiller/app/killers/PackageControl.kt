package ru.antikiller.app.killers

import kotlinx.serialization.Serializable
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.changeState

@Serializable
enum class PackageState {
    ENABLED,
    DISABLED,

    /** Удалено для пользователя, но осталось в системном разделе. */
    REMOVED,

    /** Такого приложения на телефоне нет. */
    MISSING,
}

sealed interface PackageChange {
    /** Нужное состояние достигнуто: это прочитано у системы, а не выведено из кода возврата. */
    data class Done(val state: PackageState) : PackageChange

    /** @param answer что ответил телефон */
    data class Failed(val state: PackageState, val answer: String) : PackageChange

    /** Приложение отключать нельзя. */
    data object Protected : PackageChange

    /** Согласия нет, оно уже использовано или дано на другое. */
    data object ConsentNeeded : PackageChange
}

/**
 * Единственный путь, которым AntiKiller отключает приложения. Запреты и согласие проверяются здесь,
 * а не в интерфейсе.
 */
class PackageControl(private val shell: ShellExecutor, private val user: Int, private val protection: Protection) {

    fun isProtected(packageName: String): Boolean = protection.isProtected(packageName)

    suspend fun state(packageName: String): PackageState {
        val name = PackageName.of(packageName)
        return when {
            isListed(name, "-d") -> PackageState.DISABLED
            isListed(name) -> PackageState.ENABLED
            isListed(name, "-u") -> PackageState.REMOVED
            else -> PackageState.MISSING
        }
    }

    suspend fun disable(packageName: String, way: DisableWay, consent: DisableConsent): PackageChange {
        if (isProtected(packageName)) return PackageChange.Protected
        if (!consent.use(packageName, way)) return PackageChange.ConsentNeeded
        val name = PackageName.of(packageName)
        return when (way) {
            DisableWay.DISABLE -> change(name, PackageState.DISABLED, "pm disable-user --user $user $name")
            DisableWay.REMOVE -> change(name, PackageState.REMOVED, "pm uninstall -k --user $user $name")
        }
    }

    /** Возвращает и отключённое, и удалённое для пользователя приложение. */
    suspend fun enable(packageName: String): PackageChange {
        val name = PackageName.of(packageName)
        if (state(packageName) == PackageState.REMOVED) {
            val answer = shell.changeState("cmd package install-existing --user $user $name")
            state(packageName).let { if (it == PackageState.REMOVED) return PackageChange.Failed(it, answer) }
        }
        val change = change(name, PackageState.ENABLED, "pm enable --user $user $name")
        if (change is PackageChange.Done) wake(name)
        return change
    }

    /**
     * После остановки Android считает приложение остановленным и не будит его до первого запуска. Чтобы
     * оно вернулось таким, каким было, отметка снимается. На Android 14 и старше такой команды может не быть.
     */
    private suspend fun wake(name: PackageName) {
        val state = shell.run(ShellCommand.read("dumpsys package $name")).stdout.lineSequence().firstOrNull { it.trim().startsWith("User $user:") }
        if (state != null && " stopped=true" in state) shell.changeState("cmd package unstop --user $user $name")
    }

    private suspend fun change(name: PackageName, target: PackageState, command: String): PackageChange {
        val answer = shell.changeState(command)
        val state = state(name.value)
        return if (state == target) PackageChange.Done(state) else PackageChange.Failed(state, answer)
    }

    /** Поиск идёт по части имени, поэтому ответ сверяется целиком. */
    private suspend fun isListed(name: PackageName, option: String = ""): Boolean {
        val options = listOf(option, "--user $user").filter { it.isNotEmpty() }.joinToString(" ")
        return shell.run(ShellCommand.read("pm list packages $options $name")).stdout.lineSequence().any { it.trim() == "package:$name" }
    }
}
