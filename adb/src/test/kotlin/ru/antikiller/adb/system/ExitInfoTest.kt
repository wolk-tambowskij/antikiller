package ru.antikiller.adb.system

import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExitInfoTest {
    private val zone = ZoneId.of("Europe/Moscow")

    private fun parse(text: String): ExitInfoParser = ExitInfoParser(zone).apply { text.lines().forEach(::add) }

    private fun time(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    /** Строки с эталонного телефона (раздел 4.1 задания) в полной записи Android 12 и новее. */
    private val android16 = """
        ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)
        Last Timestamp of Persistence Into Persistent Storage: 2026-07-14 10:00:00.000
          package: com.sebbia.delivery.client
            Historical Process Exit for uid=10321
                ApplicationExitInfo #0:
                  timestamp=2026-07-14 09:41:12.345 pid=22971 realUid=10321 packageUid=10321 definingUid=10321 user=0
                  process=com.sebbia.delivery.client reason=13 (OTHER KILLS BY SYSTEM) subreason=12 (KILL PID) status=0
                  importance=230 pss=0,00 rss=0,00 description=by PriScreenOffKiller (4622) state=71 bytes trace=null
                ApplicationExitInfo #1:
                  timestamp=2026-07-14 08:00:00.001 pid=2200 realUid=10321 packageUid=10321 definingUid=10321 user=0
                  process=com.sebbia.delivery.client:push reason=13 (OTHER KILLS BY SYSTEM) subreason=3 (TOO MANY EMPTY PROCS) status=0
                  importance=400 pss=0,00 rss=1,2MB description=too many empty state=empty trace=null
          package: com.whatsapp.w4b
            Historical Process Exit for uid=10333
                ApplicationExitInfo #0:
                  timestamp=2026-07-14 09:41:12.500 pid=100 realUid=10333 packageUid=10333 definingUid=10333 user=0
                  process=com.whatsapp.w4b reason=10 (USER REQUESTED) subreason=21 (FORCE STOP) status=0
                  importance=125 pss=0,00 rss=0,00 description=stop com.whatsapp.w4b due to from pid 4779 (com.pri.screenoff.killer) state=empty trace=null
          package: ru.oneme.app
            Historical Process Exit for uid=10334
                ApplicationExitInfo #0:
                  timestamp=2026-07-14 09:50:00.000 pid=101 realUid=10334 packageUid=10334 definingUid=10334 user=0
                  process=ru.oneme.app reason=10 (USER REQUESTED) subreason=21 (FORCE STOP) status=0
                  importance=400 pss=0.00 rss=0.00 description=stop ru.oneme.app due to from pid 3533 (com.android.launcher3) state=empty trace=null
                ApplicationExitInfo #1:
                  timestamp=2026-07-14 09:40:00.000 pid=99 realUid=10334 packageUid=10334 definingUid=10334 user=0
                  process=ru.oneme.app reason=4 (APP CRASH(EXCEPTION)) subreason=0 (UNKNOWN) status=0
                  importance=100 pss=0.00 rss=0.00 description=crash state=empty trace=null
                ApplicationExitInfo #2:
                  timestamp=2026-07-14 09:30:00.000 pid=98 realUid=10334 packageUid=10334 definingUid=10334 user=0
                  process=ru.oneme.app reason=1 (EXIT_SELF) subreason=0 (UNKNOWN) status=0
                  importance=100 pss=0.00 rss=0.00 description=null state=empty trace=null
    """.trimIndent()

    @Test
    fun `formats of the reference phone`() {
        val parser = parse(android16)
        assertTrue(parser.isRecognized)
        val exits = parser.finish()
        assertEquals(6, exits.size)
        assertEquals(
            ProcessExit(
                "com.sebbia.delivery.client", "com.sebbia.delivery.client", 22971, time("2026-07-14T09:41:12.345"),
                reason = 13, subreason = 12, description = "by PriScreenOffKiller (4622)",
            ),
            exits.first(),
        )
        assertEquals("", exits.last().description)
    }

    @Test
    fun `who killed whom`() {
        val kills = parse(android16).finish().mapNotNull { Kill.of(it.packageName, it.pid, it.timeMillis, it.description) }
        assertEquals(
            listOf(
                Kill("com.sebbia.delivery.client", 22971, time("2026-07-14T09:41:12.345"), KillKind.KILL_PIDS, "PriScreenOffKiller", 4622),
                Kill("com.sebbia.delivery.client", 2200, time("2026-07-14T08:00:00.001"), KillKind.PROCESS_LIMIT),
                Kill("com.whatsapp.w4b", 100, time("2026-07-14T09:41:12.500"), KillKind.FORCE_STOP, "com.pri.screenoff.killer", 4779),
                Kill("ru.oneme.app", 101, time("2026-07-14T09:50:00"), KillKind.FORCE_STOP, "com.android.launcher3", 3533),
            ),
            kills,
        )
    }

    @Test
    fun `android 11 keeps every field on its own line`() {
        val exits = parse(
            """
            ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)
              package: com.example
                Historical Process Exit for userId=0
                    ApplicationExitInfo #0:
                      timestamp=2021-01-02 03:04:05.006
                      pid=12
                      realUid=10100
                      user=0
                      process=com.example
                      reason=13 (OTHER KILLS BY SYSTEM)
                      status=0
                      importance=400
                      pss=0.00
                      description=stop com.example due to from pid 77
                      state=empty
                      trace=null
            """.trimIndent(),
        ).finish()
        val exit = exits.single()
        assertEquals(time("2021-01-02T03:04:05.006"), exit.timeMillis)
        assertNull(exit.subreason)
        assertEquals(Kill("com.example", 12, exit.timeMillis, KillKind.FORCE_STOP, by = null, byPid = 77), Kill.of("com.example", 12, exit.timeMillis, exit.description))
    }

    @Test
    fun `language of the phone and unknown lines do not matter`() {
        val exits = parse(
            """
            ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)
              vendor line=?
              package: com.example
                    ApplicationExitInfo #0:
                      timestamp=٢٠٢٦-٠٧-١٤ ٠٩:٤١:١٢٫٣ pid=1 user=0
                      process=com.example reason=13 (X) subreason=12 (Y)
                    ApplicationExitInfo #1:
                      timestamp=٢٠٢٦-٠٧-١٤ ٠٩:٤١:١٢.٣٤٥ pid=2 vendorField=a b user=0
                      process=com.example vendor=1 reason=13 (X) subreason=12 (Y) status=0
                      importance=230 pss=٠٫٠٠ description=by Some Killer, pid=9 state=on (5) state=71 bytes trace=null
                    ApplicationExitInfo #2:
                      pid=3
            """.trimIndent(),
        ).finish()
        // Первая и последняя записи неполные: пропускаются, но разбор не останавливают.
        val exit = exits.single()
        assertEquals(2, exit.pid)
        assertEquals(time("2026-07-14T09:41:12.345"), exit.timeMillis)
        assertEquals("by Some Killer, pid=9 state=on (5)", exit.description)
    }

    @Test
    fun `other answers are not taken for the log`() {
        val parser = parse("Bad activity command, or no activities match: exit-info\nUse -h for help.")
        assertFalse(parser.isRecognized)
        assertEquals(emptyList(), parser.finish())
    }

    @Test
    fun `closing for other reasons is not a kill`() {
        listOf(
            "", "crash", "remove task", "stop com.a due to pkg removed", "stop com.a due to installPackageLI", "stop user 10 due to finish user",
            "empty for 1800s", "bg anr", "user request after error",
        ).forEach { assertNull(Kill.of("com.a", 1, 0, it), it) }
        assertEquals(KillKind.PROCESS_LIMIT, Kill.of("com.a", 1, 0, "too many cached")?.kind)
        assertEquals(KillKind.KILL_BACKGROUND, Kill.of("com.a", 1, 0, "kill background")?.kind)
    }

    @Test
    fun `series of stops after the screen goes off points to duraspeed`() {
        fun stop(victim: String, seconds: Int, by: String = "system") = Kill(victim, 1, seconds * 1000L, KillKind.FORCE_STOP, by, 1500)
        val series = listOf(stop("com.a", 111), stop("com.b", 112), stop("com.c", 113, "com.android.launcher3"))
        val lonely = listOf(stop("com.a", 511), stop("com.b", 700))
        assertEquals(series.take(2), (series + lonely).stoppedAfterScreenOff(listOf(100_000L, 500_000L)))
        assertEquals(emptyList(), series.stoppedAfterScreenOff(emptyList()))
    }
}
