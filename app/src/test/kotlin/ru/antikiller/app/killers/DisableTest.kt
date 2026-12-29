package ru.antikiller.app.killers

import kotlinx.coroutines.runBlocking
import org.junit.Test
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult
import ru.antikiller.analyzer.killers.DisableLevel
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration

class DisableTest {
    private val killer = "com.pri.screenoff.killer"
    private val dura = "com.mediatek.duraspeed"

    private fun packages(phone: FakePhone, inUse: Set<String> = emptySet()) = PackageControl(phone, 0, Protection(base) { inUse })

    private fun steps(phone: FakePhone) = DisableSteps(packages(phone), SwitchControl(phone, 0))

    private fun consent(name: String, way: DisableWay = DisableWay.DISABLE) = DisableConsent.givenByOwner(name, way)

    private suspend fun DisableSteps.disable(name: String, isSwitchedOffByOwner: Boolean = false) =
        disable(name, base.find(name), DisableWay.DISABLE, consent(name), isSwitchedOffByOwner)

    @Test
    fun `protected packages cannot be disabled even with consent`() = runBlocking {
        val launcher = "com.vendor.launcher"
        val forbidden = listOf(
            "android", "com.android.systemui", "com.android.settings", "com.android.phone", "com.android.shell", "com.android.providers.media",
            "com.google.android.packageinstaller", "com.google.android.permissioncontroller", "com.google.android.gms", launcher,
        ) + base.killers.filter { it.level == DisableLevel.KEEP }.map { it.packageName }
        val phone = FakePhone(*forbidden.map { it to PackageState.ENABLED }.toTypedArray())
        for (name in forbidden) for (way in DisableWay.entries) {
            assertEquals(PackageChange.Protected, packages(phone, setOf(launcher)).disable(name, way, consent(name, way)), name)
            val steps = DisableSteps(packages(phone, setOf(launcher)), SwitchControl(phone, 0))
            assertEquals(DisableResult.Changed(PackageChange.Protected), steps.disable(name, base.find(name), way, consent(name, way)), name)
        }
        assertEquals(emptyList(), phone.changes)
    }

    @Test
    fun `consent works once and only for what was shown`() = runBlocking {
        val phone = FakePhone(killer to PackageState.ENABLED, "com.other" to PackageState.ENABLED)
        val control = packages(phone)
        val consent = consent(killer)
        assertEquals(PackageChange.ConsentNeeded, control.disable("com.other", DisableWay.DISABLE, consent))
        assertEquals(PackageChange.ConsentNeeded, control.disable(killer, DisableWay.REMOVE, consent))
        assertEquals(PackageChange.Done(PackageState.DISABLED), control.disable(killer, DisableWay.DISABLE, consent))
        assertEquals(PackageChange.ConsentNeeded, control.disable(killer, DisableWay.DISABLE, consent))
    }

    @Test
    fun `package is disabled, removed and brought back`() = runBlocking {
        val phone = FakePhone(killer to PackageState.ENABLED)
        val control = packages(phone)
        assertEquals(PackageChange.Done(PackageState.DISABLED), control.disable(killer, DisableWay.DISABLE, consent(killer)))
        assertEquals(PackageChange.Done(PackageState.REMOVED), control.disable(killer, DisableWay.REMOVE, consent(killer, DisableWay.REMOVE)))
        assertEquals(PackageChange.Done(PackageState.ENABLED), control.enable(killer))
        assertEquals(
            listOf(
                "pm disable-user --user 0 $killer", "pm uninstall -k --user 0 $killer",
                "cmd package install-existing --user 0 $killer", "pm enable --user 0 $killer",
            ),
            phone.changes,
        )
    }

    @Test
    fun `state is read exactly and not by a similar name`() = runBlocking {
        val phone = FakePhone("$killer.extra" to PackageState.DISABLED, "com.other" to PackageState.REMOVED)
        assertEquals(PackageState.MISSING, packages(phone).state(killer))
        assertEquals(PackageState.REMOVED, packages(phone).state("com.other"))
    }

    @Test
    fun `refusal of the firmware is not taken for success`() = runBlocking {
        val phone = FakePhone(killer to PackageState.ENABLED).apply { refuses = true }
        val failed = assertIs<PackageChange.Failed>(packages(phone).disable(killer, DisableWay.DISABLE, consent(killer)))
        assertEquals(PackageState.ENABLED, failed.state)
        assertTrue("SecurityException" in failed.answer)
    }

    @Test
    fun `after a lost connection the state is read and the command is not repeated`() = runBlocking {
        val phone = FakePhone(killer to PackageState.ENABLED).apply { losesConnection = true }
        assertEquals(PackageChange.Done(PackageState.DISABLED), packages(phone).disable(killer, DisableWay.DISABLE, consent(killer)))
        assertEquals(1, phone.changes.size)
    }

    @Test
    fun `duraspeed is stopped before its app is disabled`() = runBlocking {
        val phone = FakePhone(dura to PackageState.ENABLED).apply { duraSpeed = true }
        phone.settings["global/setting.duraspeed.enabled"] = "1"
        val steps = steps(phone)
        val original = steps.original(dura, base.find(dura), 5)
        assertEquals(DisableResult.Changed(PackageChange.Done(PackageState.DISABLED)), steps.disable(dura))
        assertEquals(
            listOf(
                "settings put --user 0 global setting.duraspeed.enabled '0'", "settings put --user 0 system setting.duraspeed.enabled '0'",
                "dumpsys duraspeed screenoffclean false", "pm disable-user --user 0 $dura",
            ),
            phone.changes,
        )
        assertEquals(false, phone.duraSpeed)

        phone.changes.clear()
        assertEquals(EnableResult(PackageChange.Done(PackageState.ENABLED), isSwitchRestored = true), steps.enable(dura, base.find(dura), original))
        // Сначала приложение, потом прежние значения: то, чего не было, удаляется.
        assertEquals(
            listOf(
                "pm enable --user 0 $dura", "settings put --user 0 global setting.duraspeed.enabled '1'",
                "settings delete --user 0 system setting.duraspeed.enabled", "dumpsys duraspeed screenoffclean true",
            ),
            phone.changes,
        )
        assertEquals(mapOf("global/setting.duraspeed.enabled" to "1"), phone.settings)
    }

    @Test
    fun `duraspeed that ignores the settings waits for the owner`() = runBlocking {
        val phone = FakePhone(dura to PackageState.ENABLED).apply { duraSpeed = true; isDuraSpeedStubborn = true }
        val steps = steps(phone)
        assertEquals(DisableResult.SwitchNeeded(SwitchState.ON), steps.disable(dura))
        // Слов владельца мало, если служба говорит, что работает.
        assertEquals(DisableResult.SwitchNeeded(SwitchState.ON), steps.disable(dura, isSwitchedOffByOwner = true))
        assertEquals(PackageState.ENABLED, phone.packages[dura])

        phone.duraSpeed = false
        assertEquals(DisableResult.Changed(PackageChange.Done(PackageState.DISABLED)), steps.disable(dura))
    }

    @Test
    fun `disabled app with a working service is enabled first`() = runBlocking {
        val phone = FakePhone(dura to PackageState.DISABLED).apply { duraSpeed = true }
        assertEquals(DisableResult.Changed(PackageChange.Done(PackageState.DISABLED)), steps(phone).disable(dura))
        assertEquals("pm enable --user 0 $dura", phone.changes.first())
        assertEquals("pm disable-user --user 0 $dura", phone.changes.last())
    }

    @Test
    fun `the mechanism is switched without touching the app`() = runBlocking {
        val switch = base.find(dura)!!.switchOff!!
        val phone = FakePhone(dura to PackageState.DISABLED).apply { duraSpeed = true }
        phone.settings["global/setting.duraspeed.enabled"] = "1"
        val before = SwitchControl(phone, 0).backup(switch)
        assertEquals(null, steps(phone).setSwitch(dura, switch, isOn = false, before = null))
        assertEquals(false, phone.duraSpeed)
        assertEquals(false, phone.screenOffClean)
        assertEquals(mapOf("global/setting.duraspeed.enabled" to "0", "system/setting.duraspeed.enabled" to "0"), phone.settings)

        // Возвращается ровно то, что было.
        assertEquals(null, steps(phone).setSwitch(dura, switch, isOn = true, before))
        assertEquals(true, phone.duraSpeed)
        assertEquals(true, phone.screenOffClean)
        assertEquals(mapOf("global/setting.duraspeed.enabled" to "1"), phone.settings)
        assertEquals(PackageState.DISABLED, phone.packages[dura])
        assertTrue(phone.changes.none { it.startsWith("pm ") })
    }

    /** Механизм выключили ещё до AntiKiller: прежнее состояние «выключен» его не включит. */
    @Test
    fun `mechanism that was off before is switched on`() = runBlocking {
        val switch = base.find(dura)!!.switchOff!!
        val phone = FakePhone(dura to PackageState.DISABLED).apply { duraSpeed = false; screenOffClean = false }
        for (table in listOf("global", "system")) phone.settings["$table/setting.duraspeed.enabled"] = "0"
        val before = SwitchControl(phone, 0).backup(switch)
        for (known in listOf(null, before)) {
            phone.duraSpeed = false
            assertEquals(null, steps(phone).setSwitch(dura, switch, isOn = true, known))
            assertEquals(true, phone.duraSpeed)
            assertEquals(setOf("1"), phone.settings.values.toSet())
            assertEquals(false, phone.screenOffClean, "включать то, что не работало, никто не просил")
        }
    }

    @Test
    fun `mechanism that ignores the command is never reported as switched`() = runBlocking {
        val switch = base.find(dura)!!.switchOff!!
        val phone = FakePhone(dura to PackageState.ENABLED).apply { duraSpeed = true; isDuraSpeedStubborn = true }
        assertEquals(KillerOutcome.SwitchNotTurned(dura), steps(phone).setSwitch(dura, switch, isOn = false, before = null))
        assertEquals(PackageState.ENABLED, phone.packages[dura])
        // Экран отключённого приложения не открыть, поэтому оно временно включается, и окно об этом говорит.
        for ((state, way) in listOf(PackageState.DISABLED to DisableWay.DISABLE, PackageState.REMOVED to DisableWay.REMOVE)) {
            phone.packages[dura] = state
            assertEquals(KillerOutcome.SwitchNeeded(dura, way, SwitchState.ON, wasDisabled = true), steps(phone).setSwitch(dura, switch, isOn = false, before = null))
            assertEquals(PackageState.ENABLED, phone.packages[dura])
        }
        phone.duraSpeed = false
        phone.packages[dura] = PackageState.DISABLED
        assertEquals(KillerOutcome.SwitchNotTurned(dura), steps(phone).setSwitch(dura, switch, isOn = true, before = null))
        assertEquals(PackageState.DISABLED, phone.packages[dura], "ради включения механизма приложение не трогаем")
    }

    @Test
    fun `end of a process is read and not guessed`() = runBlocking {
        /** @param looks процессы при каждом следующем взгляде; последний ответ повторяется */
        suspend fun stop(phone: FakePhone, name: String, vararg looks: List<Int>): KillerOutcome {
            var look = 0
            return ProcessStop(phone, 0, Protection(base) { emptySet() }, pause = Duration.ZERO) { looks[minOf(look++, looks.lastIndex)] }.stop(name)
        }
        val phone = FakePhone(killer to PackageState.DISABLED)
        assertEquals(KillerOutcome.ProcessStopped(killer), stop(phone, killer, listOf(100), emptyList()))
        assertEquals(KillerOutcome.ProcessStopped(killer), stop(phone, killer, listOf(100), listOf(100), emptyList()), "завершается не сразу")
        assertEquals(KillerOutcome.ProcessStays(killer, isRestarted = false, "Success"), stop(phone, killer, listOf(100)))
        assertEquals(KillerOutcome.ProcessStays(killer, isRestarted = true, "Success"), stop(phone, killer, listOf(100), emptyList(), listOf(200)))
        assertEquals(setOf("am force-stop --user 0 $killer"), phone.changes.toSet())

        val other = FakePhone("com.android.systemui" to PackageState.ENABLED)
        assertEquals(KillerOutcome.Forbidden("com.android.systemui"), stop(other, "com.android.systemui", listOf(1)))
        assertEquals(emptyList(), other.changes)
    }

    /** Остановленное приложение Android не будит, поэтому после возврата отметка снимается. */
    @Test
    fun `app that was stopped wakes up when it is enabled again`() = runBlocking {
        val phone = FakePhone(killer to PackageState.DISABLED).apply { stopped += killer }
        assertEquals(PackageChange.Done(PackageState.ENABLED), packages(phone).enable(killer))
        assertEquals(listOf("pm enable --user 0 $killer", "cmd package unstop --user 0 $killer"), phone.changes)
        assertEquals(emptySet(), phone.stopped)
    }

    @Test
    fun `without the service the owner turns the switch off`() = runBlocking {
        val phone = FakePhone(dura to PackageState.ENABLED)
        val steps = steps(phone)
        assertEquals(DisableResult.SwitchNeeded(SwitchState.UNKNOWN), steps.disable(dura))
        assertEquals(emptyList(), phone.changes, "настройки службы, которой нет, трогать незачем")
        assertEquals(DisableResult.Changed(PackageChange.Done(PackageState.DISABLED)), steps.disable(dura, isSwitchedOffByOwner = true))
    }

    @Test
    fun `stopped service is trusted by its settings and the app is not enabled for nothing`() = runBlocking {
        val phone = FakePhone(dura to PackageState.DISABLED)
        for (table in listOf("global", "system")) phone.settings["$table/setting.duraspeed.enabled"] = "0"
        val result = steps(phone).disable(dura, base.find(dura), DisableWay.REMOVE, consent(dura, DisableWay.REMOVE))
        assertEquals(DisableResult.Changed(PackageChange.Done(PackageState.REMOVED)), result)
        assertEquals(listOf("pm uninstall -k --user 0 $dura"), phone.changes)
    }

    @Test
    fun `disabled app is removed even if the phone does not know about its switch`() = runBlocking {
        val phone = FakePhone(dura to PackageState.DISABLED)
        val result = steps(phone).disable(dura, base.find(dura), DisableWay.REMOVE, consent(dura, DisableWay.REMOVE))
        assertEquals(DisableResult.Changed(PackageChange.Done(PackageState.REMOVED)), result)
        assertEquals(listOf("pm uninstall -k --user 0 $dura"), phone.changes)
    }

    @Test
    fun `app enabled for its switch is reported as such`() = runBlocking {
        val phone = FakePhone(dura to PackageState.DISABLED).apply { duraSpeed = true; isDuraSpeedStubborn = true }
        assertEquals(DisableResult.SwitchNeeded(SwitchState.ON, wasDisabled = true), steps(phone).disable(dura))
        assertEquals(PackageState.ENABLED, phone.packages[dura])
    }

    @Test
    fun `reboot falls back to the second command and never hides a failure`() = runBlocking {
        class Phone(val answer: (String) -> ShellResult) : ShellExecutor {
            val commands = ArrayList<String>()
            override suspend fun run(command: ShellCommand) = answer(command.text).also { commands += command.text }
            override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit) = error("not used")
        }
        // Android 8: у shell нет права на первую команду, а вторая обрывает связь.
        val old = Phone { if (it == "reboot") throw ShellException.ConnectionLost(null, outcomeUnknown = true) else ShellResult(137, "", "SecurityException") }
        assertEquals(null, rebootPhone(old))
        val new = Phone { ShellResult(0, "", "") }
        assertEquals(null, rebootPhone(new))
        assertEquals(listOf("svc power reboot"), new.commands)
        assertEquals(KillerOutcome.NotRebooted("denied"), rebootPhone(Phone { ShellResult(1, "", "denied") }))
        assertEquals(KillerOutcome.NoConnection, rebootPhone(Phone { throw ShellException.ConnectionLost(null) }))
    }

    @Test
    fun `config of duraspeed`() {
        val dump = KeyedDump.parse("DuraSpeedConfig\nPlatformWhitelist: [com.android.phone, com.mediatek.ims]\nAppWhitelist:\n  com.whatsapp\n  ru.oneme.app\nScreenOffClean: false\nVersion=3")
        assertEquals(false, dump.flag("ScreenOffClean"))
        assertEquals(listOf("com.android.phone", "com.mediatek.ims"), dump.packages("PlatformWhitelist"))
        assertEquals(listOf("com.whatsapp", "ru.oneme.app"), dump.packages("AppWhitelist"))
        assertEquals(null, dump.flag("Unknown"))
        assertEquals(emptyList(), dump.packages("Unknown"))
        assertEquals(false, KeyedDump.flagOf("false\n"))
        assertEquals(true, KeyedDump.flagOf("DuraSpeed enabled: TRUE"))
        assertEquals(null, KeyedDump.flagOf("usage: status [true|false]"))
        assertEquals(null, KeyedDump.flagOf(""))
    }
}
