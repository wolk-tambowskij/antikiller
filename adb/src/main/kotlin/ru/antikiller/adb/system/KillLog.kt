package ru.antikiller.adb.system

/**
 * Собирает завершения из `logcat -v epoch`: на Android 8–10 журнала завершений ещё нет. Кого завершили,
 * записано в буфере `events`, а кто попросил остановить, в буфере `system`.
 */
class KillLogParser {
    private class Death(val pid: Int, val process: String, val timeMillis: Long, val reason: String)
    private class ForceStop(val packageName: String, val timeMillis: Long, val reason: String)
    class Start(val pid: Int, val process: String, val timeMillis: Long)

    private val kills = ArrayList<Death>()
    private val deaths = ArrayList<Death>()
    private val stops = ArrayList<ForceStop>()
    private val mutableStarts = ArrayList<Start>()
    private val mutableScreenOffs = ArrayList<Long>()
    private var firstEvent = Long.MAX_VALUE

    /** Когда какой процесс получил свой номер: по нему находится инициатор остановки. */
    val starts: List<Start> get() = mutableStarts

    /** Когда гас экран. */
    val screenOffs: List<Long> get() = mutableScreenOffs

    fun add(line: String) {
        val match = LINE.find(line.trim()) ?: return
        val (seconds, millis, tag, message) = match.destructured
        val time = seconds.toLong() * 1000 + millis.take(3).toLong()
        when (tag) {
            "am_kill" -> event(message, 5, time)?.let { kills += Death(it[1].number() ?: return, it[2], time, it[4]) }
            "am_proc_died" -> event(message, 3, time)?.let { deaths += Death(it[1].number() ?: return, it[2], time, "") }
            "am_proc_start" -> event(message, 4, time)?.let { mutableStarts += Start(it[1].number() ?: return, it[3], time) }
            "power_screen_state" -> event(message, 1, time)?.let { if (it[0] == "0") mutableScreenOffs += time }
            "ActivityManager" -> FORCE_STOP.matchEntire(message)?.let { stops += ForceStop(it.groupValues[1], time, it.groupValues[2]) }
        }
    }

    fun kills(): List<Kill> {
        val result = ArrayList<Kill>()
        for (death in kills) {
            val victim = death.process.substringBefore(':')
            val kill = Kill.of(victim, death.pid, death.timeMillis, death.reason) ?: continue
            if (kill.kind != KillKind.FORCE_STOP || kill.byPid != null) {
                result += kill
                continue
            }
            val stop = stops.lastOrNull { it.packageName == kill.victim && death.timeMillis - it.timeMillis in -SAME_MOMENT..SAME_MOMENT }
            if (stop == null) result += kill
            else Kill.of(kill.victim, death.pid, death.timeMillis, "stop ${kill.victim} due to ${stop.reason}")?.let(result::add)
        }
        // Буфер событий мог уже перезаписаться: тогда от остановки осталась только строка из `system`.
        stops.filter { it.timeMillis < firstEvent }.mapNotNullTo(result) {
            Kill.of(it.packageName, 0, it.timeMillis, "stop ${it.packageName} due to ${it.reason}")
        }
        return result.sortedBy { it.timeMillis }
    }

    /**
     * Процессы, которые исчезли без записи о том, что их завершил Android: их мог закрыть `lmkd`,
     * сигнал от другого процесса или они вышли сами.
     */
    fun unexplainedDeaths(): Int = deaths.count { death ->
        kills.none { it.pid == death.pid && death.timeMillis - it.timeMillis in 0..DIES_WITHIN }
    }

    /** Поля события. В последнем поле запятые принадлежат тексту. */
    private fun event(message: String, atLeast: Int, time: Long): List<String>? {
        firstEvent = minOf(firstEvent, time)
        val fields = message.removeSurrounding("[", "]").split(",", limit = maxOf(atLeast, 5)).map { it.trim() }
        return fields.takeIf { it.size >= atLeast }
    }

    private companion object {
        const val SAME_MOMENT = 5_000L
        const val DIES_WITHIN = 30_000L

        /** `1798478649.041  1234  1240 I am_kill : [0,4622,com.whatsapp,900,stop com.whatsapp]` */
        val LINE = Regex("""^(\d{9,11})\.(\d{3,6})\s+(?:\S+\s+)?\d+\s+\d+\s+[VDIWEF]\s+(\S+?)\s*:\s?(.*)$""")
        val FORCE_STOP = Regex("""Force stopping (\S+) appid=\d+ user=-?\d+: (.*)""")
    }
}
