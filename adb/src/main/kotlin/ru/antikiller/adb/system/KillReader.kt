package ru.antikiller.adb.system

import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import kotlin.time.Duration.Companion.minutes

enum class KillSource { EXIT_INFO, LOGCAT }

data class KillSnapshot(
    val kills: List<Kill>,
    val screenOffs: List<Long>,
    val source: KillSource,
)

/** Читает, кто и кого останавливал. Способ выбирает по ответу телефона, а не по версии Android. */
class KillReader(
    private val shell: ShellExecutor,
    /** Когда телефон включился: номера процессов имеют смысл только с этого момента. */
    private val bootTimeMillis: Long,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun read(): KillSnapshot {
        val exits = ExitInfoParser()
        shell.stream(ShellCommand.read("dumpsys activity exit-info", TIMEOUT), exits::add)
        val log = KillLogParser()
        shell.stream(ShellCommand.read("logcat -d -v epoch -b events -s $EVENTS", TIMEOUT), log::add)
        val source = if (exits.isRecognized) KillSource.EXIT_INFO else KillSource.LOGCAT
        val kills = if (exits.isRecognized) {
            exits.finish().mapNotNull { Kill.of(it.packageName, it.pid, it.timeMillis, it.description) }
        } else {
            shell.stream(ShellCommand.read("logcat -d -v epoch -b system -s ActivityManager:I", TIMEOUT), log::add)
            log.kills()
        }
        // Процесс может жить под двумя пакетами с общим идентификатором и попасть в журнал дважды.
        return KillSnapshot(named(kills.distinctBy { Triple(it.victim, it.pid, it.timeMillis) }, log.starts), log.screenOffs, source)
    }

    /** До Android 13 в журнале только номер процесса, который остановил. Узнаём, чей это был номер. */
    private suspend fun named(kills: List<Kill>, starts: List<KillLogParser.Start>): List<Kill> {
        if (kills.none(::needsName)) return kills
        val running = RunningProcess.read(shell, now())
        return kills.map { kill ->
            if (!needsName(kill)) return@map kill
            val name = starts.lastOrNull { it.pid == kill.byPid && it.timeMillis <= kill.timeMillis }?.process
                ?: running.firstOrNull { it.pid == kill.byPid && it.startMillis <= kill.timeMillis }?.name
            kill.copy(by = if (name == "system_server") Kill.SYSTEM else name)
        }
    }

    private fun needsName(kill: Kill) = kill.by == null && kill.byPid != null && kill.timeMillis > bootTimeMillis

    private companion object {
        const val EVENTS = "am_kill am_proc_died am_proc_start power_screen_state"
        val TIMEOUT = 2.minutes
    }
}
