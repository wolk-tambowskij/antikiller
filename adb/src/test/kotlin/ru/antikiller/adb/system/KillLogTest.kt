package ru.antikiller.adb.system

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KillLogTest {
    private val events = """
        --------- beginning of events
        1600000000.000  1500  1600 I am_proc_start: [0,4779,1000,com.vendor.cleaner,service,com.vendor.cleaner/.CleanService]
        1600000100.000  1500  1600 I power_screen_state: [0,2,0,0,120]
        1600000110.100  1500  1600 I am_kill : [0,3001,com.chat,900,stop com.chat]
        1600000110.150  1500  1700 I am_proc_died: [0,3001,com.chat,900,17]
        1600000111.000  1500  1600 I am_kill : [0,3002,com.mail:push,915,too many empty]
        1600000112.000  1500  1600 I am_kill : [0,3003,com.game,920,by Night, Cleaner (4779)]
        1600000113.000  1500  1600 I am_proc_died: [0,3004,com.map,900,17]
        1600000114.000  1500  1600 I power_screen_state: [1,2,0,0,120]
        1600000115.000  1500  1600 I am_kill : [0,3005,com.shop,100,crash]
        am_kill junk
        1600000116.000  1500  1600 I am_kill : [0]
    """.trimIndent()

    private val system = """
        --------- beginning of system
        1599999000.000  1500  1500 I ActivityManager: Force stopping com.early appid=10100 user=0: from pid 4500
        1600000110.090  1500  1500 I ActivityManager: Force stopping com.chat appid=10101 user=0: from pid 4779
        1600000110.095  1500  1500 I ActivityManager: Force stopping com.sleeping appid=10102 user=0: from pid 4779
        1600000110.099  1500  1500 I ActivityManager: Force stopping u10: finish user
        1600000120.000  1500  1500 I ActivityManager: Displayed com.chat/.Main: +300ms
    """.trimIndent()

    private fun parse(vararg text: String) = KillLogParser().apply { text.forEach { it.lines().forEach(::add) } }

    @Test
    fun `events and system log are joined`() {
        val log = parse(events, system)
        assertEquals(
            listOf(
                // Событий за это время уже нет, осталась только строка о полной остановке.
                Kill("com.early", 0, 1_599_999_000_000, KillKind.FORCE_STOP, null, 4500),
                Kill("com.chat", 3001, 1_600_000_110_100, KillKind.FORCE_STOP, null, 4779),
                Kill("com.mail", 3002, 1_600_000_111_000, KillKind.PROCESS_LIMIT),
                Kill("com.game", 3003, 1_600_000_112_000, KillKind.KILL_PIDS, "Night, Cleaner", 4779),
            ),
            log.kills(),
        )
        assertEquals(listOf(1_600_000_100_000), log.screenOffs)
        assertEquals(1, log.unexplainedDeaths())
    }

    @Test
    fun `stop without the system log is still a kill`() {
        assertEquals(Kill("com.chat", 3001, 1_600_000_110_100, KillKind.FORCE_STOP), parse(events).kills().first())
    }

    @Test
    fun `old phone is read through logcat and the initiator gets a name`() = runTest {
        val shell = FakeShell { command ->
            when {
                "exit-info" in command -> "Bad activity command, or no activities match: exit-info"
                "-b events" in command -> events
                "-b system" in command -> system
                command.startsWith("ps ") -> "  PID     ELAPSED NAME\n 4500    10:00 com.other\n 4779 1-02:00:00 com.vendor.cleaner"
                else -> null
            }
        }
        val snapshot = KillReader(shell, bootTimeMillis = 1_599_999_500_000, now = { 1_600_000_200_000 }).read()
        assertEquals(KillSource.LOGCAT, snapshot.source)
        assertEquals(listOf(null, "com.vendor.cleaner", null, "Night, Cleaner"), snapshot.kills.map { it.by })
        assertTrue(shell.commands.none { it.mutating })
    }

    @Test
    fun `new phone is read through exit-info`() = runTest {
        val shell = FakeShell { command -> if ("exit-info" in command) "ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)" else "" }
        val snapshot = KillReader(shell, bootTimeMillis = 0).read()
        assertEquals(KillSource.EXIT_INFO, snapshot.source)
        assertFalse(shell.commands.any { "-b system" in it.text })
    }

    @Test
    fun `name is not taken from a process that started later`() = runTest {
        val shell = FakeShell { command ->
            when {
                "exit-info" in command -> null
                "-b system" in command -> system
                command.startsWith("ps ") -> " 4779 00:05 com.innocent"
                else -> ""
            }
        }
        val kills = KillReader(shell, bootTimeMillis = 0, now = { 1_600_000_200_000 }).read().kills
        assertEquals(setOf<String?>(null), kills.map { it.by }.toSet())
    }
}
