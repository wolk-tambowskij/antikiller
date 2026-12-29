package ru.antikiller.app.killers

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.antikiller.adb.system.Kill
import ru.antikiller.adb.system.KillKind
import ru.antikiller.analyzer.killers.DisableLevel
import ru.antikiller.analyzer.killers.KillCall
import ru.antikiller.analyzer.killers.KillCode
import ru.antikiller.analyzer.killers.KillTrigger
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatalogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val killer = "com.pri.screenoff.killer"
    private val dura = "com.mediatek.duraspeed"
    private val code = KillCode(setOf(KillCall.FORCE_STOP), setOf(KillTrigger.SCREEN_OFF), "a.B")

    private class Apps(vararg states: Pair<String, PackageState>) : InstalledApps {
        private val states = states.toMap()
        override fun state(packageName: String) = states[packageName] ?: PackageState.MISSING
        override fun ownerOf(process: String) = process.substringBefore(':').takeIf { it in states }
        override val closedByOwnerFrom = setOf("com.android.launcher3", "com.android.settings")
    }

    private fun stop(victim: String, by: String?, time: Long = 1, kind: KillKind = KillKind.FORCE_STOP) = Kill(victim, time.toInt(), time, kind, by, 7)

    private fun build(apps: Apps, code: Map<String, KillCode> = emptyMap(), kills: List<Kill> = emptyList(), screenOffs: List<Long> = emptyList()) =
        KillerCatalog.build(base, apps, base::isProtected, code, KillHistory(kills, screenOffs), bootMillis = 25)

    @Test
    fun `killer is confirmed by all three sources`() {
        val report = build(
            Apps(killer to PackageState.ENABLED, "com.chat" to PackageState.ENABLED),
            mapOf(killer to code),
            listOf(stop("com.chat", killer, 10), stop("com.mail", "PriScreenOffKiller", 20, KillKind.KILL_PIDS), stop("com.chat", "PriScreenOffKiller", 30, KillKind.KILL_PIDS)),
        )
        val entry = report.entries.single()
        assertEquals(setOf(Basis.KNOWN, Basis.CODE, Basis.LOG), entry.basis)
        assertEquals(KillSummary(3, listOf("com.chat" to 2, "com.mail" to 1), 30), entry.kills)
        assertEquals(DisableLevel.RECOMMENDED, entry.level)
        assertEquals(1, entry.killsSinceBoot)
    }

    @Test
    fun `what was disabled here stays in the list when the log is empty`() {
        val apps = Apps("com.vendor.cleaner" to PackageState.DISABLED)
        assertEquals(emptyList(), build(apps).entries)
        val entry = KillerCatalog.build(base, apps, base::isProtected, emptyMap(), KillHistory(), 25, setOf("com.vendor.cleaner", "com.gone")).entries.single()
        assertEquals("com.vendor.cleaner", entry.packageName)
        assertEquals(setOf(Basis.OWNER), entry.basis)
        assertTrue(entry.isSuspicion)
    }

    @Test
    fun `closing by the owner and by the app itself is not killing`() {
        val report = build(
            Apps("com.android.launcher3" to PackageState.ENABLED, "com.android.settings" to PackageState.ENABLED, "com.chat" to PackageState.ENABLED),
            kills = listOf(stop("com.chat", "com.android.launcher3"), stop("com.chat", "com.android.settings", 2), stop("com.chat", "com.chat:push", 3)),
        )
        assertEquals(KillerReport(emptyList(), null, null, null), report)
    }

    @Test
    fun `unknown app is only a suspicion`() {
        val report = build(
            Apps("com.vendor.power" to PackageState.ENABLED, "com.vendor.clean" to PackageState.DISABLED),
            mapOf("com.vendor.clean" to code), listOf(stop("com.chat", "com.vendor.power:core")),
        )
        assertEquals(listOf("com.vendor.power" to setOf(Basis.LOG), "com.vendor.clean" to setOf(Basis.CODE)), report.entries.map { it.packageName to it.basis })
        assertTrue(report.entries.all { it.isSuspicion && it.level == DisableLevel.CAREFUL })
    }

    @Test
    fun `packages that are not on the phone are not shown`() = assertEquals(emptyList(), build(Apps()).entries)

    @Test
    fun `system alone proves nothing but a series after the screen goes off points to duraspeed`() {
        val kills = listOf(stop("com.a", Kill.SYSTEM, 111_000), stop("com.b", Kill.SYSTEM, 112_000), stop("com.c", Kill.SYSTEM, 900_000))
        val withDura = build(Apps(dura to PackageState.ENABLED), kills = kills, screenOffs = listOf(100_000))
        assertEquals(2, withDura.entries.single().kills?.count)
        assertEquals(1, withDura.bySystem?.count)
        val without = build(Apps(), kills = kills, screenOffs = listOf(100_000))
        assertEquals(emptyList(), without.entries)
        assertEquals(3, without.bySystem?.count)
    }

    @Test
    fun `limit and unknown initiators are counted apart`() {
        val report = build(Apps(), kills = listOf(stop("com.a", null, 1, KillKind.PROCESS_LIMIT), stop("com.b", null, 2), stop("com.c", "gone.process", 3)))
        assertEquals(1, report.byLimit?.count)
        assertEquals(2, report.byUnknown?.count)
    }

    @Test
    fun `history collects short logs without duplicates`() {
        val day = 86_400_000L
        val now = 100 * day
        val first = KillHistory().plus(listOf(stop("com.a", null, now - day), stop("com.old", "x", now - 40 * day)), listOf(now - day), now)
        assertEquals(1, first.kills.size)
        val second = first.plus(listOf(stop("com.a", killer, now - day), stop("com.b", killer, now)), listOf(now - day, now), now)
        assertEquals(listOf("com.a" to killer, "com.b" to killer), second.kills.map { it.victim to it.by })
        assertEquals(listOf(now - day, now), second.screenOffs)
        // Имя, которое уже известно, позднее чтение не стирает.
        assertEquals(killer, second.plus(listOf(stop("com.a", null, now - day)), emptyList(), now).kills.first().by)
    }

    @Test
    fun `switched off mechanism is remembered until it is switched on or its app changes`() {
        val original = Original(PackageState.ENABLED, SwitchBackup(emptyMap(), emptyMap()), 5)
        val off = KillerMemory().remember(killer, original).switched(killer, isOn = false)
        assertEquals(setOf(killer), off.switchedOff)
        assertEquals(KillerMemory(), off.switched(killer, isOn = true))
        assertEquals(emptySet(), off.enabled(killer, 1).switchedOff)
        assertEquals(KillerMemory(), off.forgotten(killer))
        // Отключённому приложению прежнее состояние ещё понадобится.
        val disabled = off.disabled(killer, 1).switched(killer, isOn = true)
        assertEquals(original, disabled.originals[killer])
        assertEquals(emptySet(), disabled.switchedOff)
    }

    @Test
    fun `memory survives a restart and a damaged file`() {
        val file = File(folder.root, "killers/state.json")
        fun open() = SavedValue(file, KillerMemory.serializer(), KillerMemory())
        val original = Original(PackageState.ENABLED, SwitchBackup(mapOf("global/a" to null), mapOf("x" to "y")), 5)
        open().update { it.remember(killer, original).copy(awaitingReboot = mapOf(killer to 3)) }
        assertEquals(original, open().value.originals[killer])
        // Второе изменение не должно подменить исходное состояние.
        open().update { it.remember(killer, original.copy(state = PackageState.DISABLED)) }
        assertEquals(PackageState.ENABLED, open().value.originals[killer]?.state)
        file.writeText("{broken")
        assertEquals(KillerMemory(), open().value)
    }

    @Test
    fun `process and service lead to different conclusions`() {
        fun verdict(
            state: PackageState = PackageState.DISABLED, pids: List<Int> = emptyList(), services: List<String> = emptyList(), kills: Int = 0,
            switch: SwitchState? = null, before: Boolean = false,
        ) = PackageCheck(killer, state, pids, services, kills, switch, before).verdict
        assertEquals(CheckVerdict.OFF, verdict())
        assertEquals(CheckVerdict.IDLE_PROCESS, verdict(pids = listOf(5)))
        assertEquals(CheckVerdict.STILL_WORKS, verdict(pids = listOf(5), services = listOf("a.S")))
        assertEquals(CheckVerdict.STILL_WORKS, verdict(kills = 1))
        assertEquals(CheckVerdict.CAME_BACK, verdict(PackageState.ENABLED))
        assertEquals(CheckVerdict.SWITCH_IS_ON, verdict(switch = SwitchState.ON))
        assertEquals(CheckVerdict.SWITCH_UNKNOWN, verdict(switch = SwitchState.UNKNOWN))
        assertEquals(CheckVerdict.IDLE_PROCESS, verdict(pids = listOf(5), switch = SwitchState.UNKNOWN))
        assertEquals(CheckVerdict.OFF, verdict(switch = SwitchState.OFF))
        assertEquals(CheckVerdict.REBOOT_NEEDED, verdict(pids = listOf(5), before = true))
    }
}
