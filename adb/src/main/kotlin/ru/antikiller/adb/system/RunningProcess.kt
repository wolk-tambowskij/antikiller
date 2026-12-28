package ru.antikiller.adb.system

import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor

/** Процесс, который работает сейчас. */
data class RunningProcess(val pid: Int, val startMillis: Long, val name: String) {
    companion object {
        suspend fun read(shell: ShellExecutor, nowMillis: Long): List<RunningProcess> =
            parse(shell.run(ShellCommand.read("ps -A -o PID,ETIME,NAME")).stdout, nowMillis)

        internal fun parse(output: String, nowMillis: Long): List<RunningProcess> = output.lineSequence().mapNotNull { line ->
            val (pid, elapsed, name) = LINE.matchEntire(line.trim())?.destructured ?: return@mapNotNull null
            RunningProcess(pid.toInt(), nowMillis - seconds(elapsed) * 1000, name)
        }.toList()

        /** `[[дни-]часы:]минуты:секунды` */
        private fun seconds(elapsed: String): Long {
            val days = elapsed.substringBefore('-', "0").toLong()
            return elapsed.substringAfter('-').split(':').fold(0L) { total, part -> total * 60 + part.toLong() } + days * 86_400
        }

        private val LINE = Regex("""(\d+)\s+((?:\d+-)?\d+(?::\d+)*)\s+(\S.*)""")
    }
}

/** Работает ли пакет прямо сейчас. Процесс и служба это разные вещи: процесс может жить и без дела. */
data class PackageActivity(val pids: List<Int>, val services: List<String>) {
    val isIdle get() = pids.isEmpty() && services.isEmpty()

    companion object {
        suspend fun read(shell: ShellExecutor, name: PackageName): PackageActivity = PackageActivity(
            pids = parsePids(shell.run(ShellCommand.read("pidof $name")).stdout),
            services = parseServices(shell.run(ShellCommand.read("dumpsys activity services $name")).stdout, name.value),
        )

        internal fun parsePids(output: String): List<Int> = output.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }

        /** Поиск в dumpsys идёт по части имени, поэтому чужие службы отсеиваются здесь. */
        internal fun parseServices(output: String, packageName: String): List<String> =
            SERVICE.findAll(output).filter { it.groupValues[1] == packageName }.map { match ->
                match.groupValues[2].let { if (it.startsWith(".")) packageName + it else it }
            }.distinct().toList()

        private val SERVICE = Regex("""\* ServiceRecord\{\S+ u\d+ ([\w.]+)/([\w.$]+)[^}]*\}""")
    }
}
