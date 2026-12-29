package ru.antikiller.app.killers

import kotlinx.coroutines.delay
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.changeState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Завершает процесс приложения так же, как кнопка «Остановить» в сведениях о нём. Процессы, которые
 * Android держит запущенными постоянно, эта команда не трогает, поэтому итог читается, а не угадывается.
 *
 * @param pidsOf номера процессов приложения на этот момент
 */
class ProcessStop(
    private val shell: ShellExecutor,
    private val user: Int,
    private val protection: Protection,
    private val pause: Duration = 700.milliseconds,
    private val pidsOf: suspend (String) -> List<Int>,
) {
    suspend fun stop(packageName: String): KillerOutcome {
        if (protection.isProtected(packageName)) return KillerOutcome.Forbidden(packageName)
        val name = PackageName.of(packageName)
        val before = pidsOf(packageName).toSet()
        val answer = shell.changeState("am force-stop --user $user $name")
        var last = emptyList<Int>()
        var quiet = 0
        repeat(LOOKS) {
            delay(pause)
            last = pidsOf(packageName)
            // Один пустой ответ ещё ничего не значит: система могла как раз запускать процесс заново.
            quiet = if (last.isEmpty()) quiet + 1 else 0
            if (quiet == ENOUGH) return KillerOutcome.ProcessStopped(packageName)
        }
        return KillerOutcome.ProcessStays(packageName, isRestarted = last.none { it in before }, answer)
    }

    private companion object {
        const val LOOKS = 5
        const val ENOUGH = 2
    }
}
