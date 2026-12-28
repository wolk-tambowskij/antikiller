package ru.antikiller.adb.system

import kotlinx.serialization.Serializable

@Serializable
enum class KillKind {
    /** Приложение остановлено целиком: не получает ни сообщений, ни будильников, пока его не откроют. */
    FORCE_STOP,

    /** Системное приложение завершило отдельные процессы и подписалось. */
    KILL_PIDS,

    /** Завершены фоновые процессы. Кто попросил, Android не записывает. */
    KILL_BACKGROUND,

    /** Процессов стало больше, чем разрешает лимит. */
    PROCESS_LIMIT,
}

/** Завершение приложения не по его воле. */
@Serializable
data class Kill(
    /** Пакет, который остановили. */
    val victim: String,
    val pid: Int,
    val timeMillis: Long,
    val kind: KillKind,
    /** Процесс, который остановил, или его подпись; `null`: неизвестно. */
    val by: String? = null,
    val byPid: Int? = null,
) {
    companion object {
        /** Так в журнале назван сам Android. */
        const val SYSTEM = "system"

        private val STOP = Regex("""stop (\S+)(?: due to (.*))?""")
        private val FROM_PID = Regex("""from pid (\d+)(?: \((.+)\))?""")
        private val SIGNED = Regex("""by (.+) \((\d+)\)""")

        /** @return `null`, если приложение закрылось само, упало, обновилось или его закрыл владелец */
        fun of(victim: String, pid: Int, timeMillis: Long, description: String): Kill? {
            val text = description.trim()
            SIGNED.matchEntire(text)?.let {
                return Kill(victim, pid, timeMillis, KillKind.KILL_PIDS, it.groupValues[1], it.groupValues[2].toIntOrNull())
            }
            if (text.startsWith("too many cached") || text.startsWith("too many empty")) {
                return Kill(victim, pid, timeMillis, KillKind.PROCESS_LIMIT)
            }
            if (text == "kill background") return Kill(victim, pid, timeMillis, KillKind.KILL_BACKGROUND)
            val stop = STOP.matchEntire(text) ?: return null
            // Остановить могут одно приложение, а завершится процесс другого, который от него зависит.
            val target = stop.groupValues[1]
            val reason = stop.groupValues[2]
            if (reason.isEmpty()) return Kill(target, pid, timeMillis, KillKind.FORCE_STOP)
            // Другие причины: обновление, удаление, отключение пакета.
            val from = FROM_PID.matchEntire(reason) ?: return null
            return Kill(target, pid, timeMillis, KillKind.FORCE_STOP, from.groupValues[2].ifEmpty { null }, from.groupValues[1].toIntOrNull())
        }
    }
}

/**
 * Остановки, которые похожи на DuraSpeed. Он работает внутри системы, поэтому в журнале назван просто
 * `system`, и выдаёт его только время: несколько приложений подряд через 10–14 секунд после гашения экрана.
 */
fun List<Kill>.stoppedAfterScreenOff(screenOffs: Collection<Long>): List<Kill> {
    val suspects = filter { it.kind == KillKind.FORCE_STOP && it.by == Kill.SYSTEM }
    return screenOffs.flatMap { off ->
        suspects.filter { it.timeMillis - off in 8_000L..17_000L }.takeIf { series -> series.distinctBy { it.victim }.size >= 2 }.orEmpty()
    }.distinct()
}
