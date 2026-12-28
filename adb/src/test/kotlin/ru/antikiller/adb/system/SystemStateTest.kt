package ru.antikiller.adb.system

import kotlinx.coroutines.test.runTest
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.ShellResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemStateTest {
    private fun settings(override: Int?, current: Int?) = """
        ACTIVITY MANAGER SETTINGS (dumpsys activity settings) activity_manager_constants:
          max_cached_processes=32
          CUR_TRIM_CACHED_PROCESSES=170
    """.trimIndent() + (override?.let { "\n  mOverrideMaxCachedProcesses=$it" } ?: "") +
        (current?.let { "\n  CUR_MAX_CACHED_PROCESSES=$it\n  CUR_MAX_EMPTY_PROCESSES=${it / 2}" } ?: "")

    @Test
    fun `process limit with and without an override`() {
        assertEquals(ProcessLimit(18, 18), ProcessLimit.parse(settings(18, 18)))
        assertTrue(ProcessLimit.parse(settings(18, 18))!!.isHidden)
        assertEquals(ProcessLimit(null, 1024), ProcessLimit.parse(settings(null, 1024)))
        assertFalse(ProcessLimit.parse(settings(null, 1024))!!.isHidden)
        // Такой лимит виден в меню «Для разработчиков»: его мог выбрать владелец.
        assertFalse(ProcessLimit.parse(settings(4, 4))!!.isHidden)
        assertNull(ProcessLimit.parse(settings(18, null)))
        assertNull(ProcessLimit.parse("Can't find service: activity"))
    }

    @Test
    fun `reset is judged by the state and not by the exit code`() = runTest {
        var limit: Int? = 18
        val shell = FakeShell { command ->
            when {
                "app_process" in command -> { limit = null; null }
                else -> settings(limit, limit ?: 1024)
            }
        }
        assertEquals(LimitReset.Done(ProcessLimit(null, 1024)), ProcessLimitControl(shell).reset("/data/app/a b/base.apk", "ru.example.Main"))
        assertEquals("CLASSPATH='/data/app/a b/base.apk' app_process /system/bin 'ru.example.Main'", shell.commands.first().text)
        assertTrue(shell.commands.first().mutating)

        val stubborn = FakeShell { command -> if ("app_process" in command) "SecurityException" else settings(18, 18) }
        assertEquals(LimitReset.StillThere(ProcessLimit(18, 18), "SecurityException"), ProcessLimitControl(stubborn).reset("/a.apk", "Main"))
    }

    @Test
    fun `reset interrupted halfway is not repeated`() = runTest {
        var resets = 0
        val shell = object : ShellExecutor {
            override suspend fun run(command: ShellCommand): ShellResult {
                if ("app_process" in command.text) {
                    resets++
                    throw ShellException.ConnectionLost(null, outcomeUnknown = true)
                }
                return ShellResult(0, settings(null, 1024), "")
            }

            override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit) = error("not used")
        }
        assertIs<LimitReset.Done>(ProcessLimitControl(shell).reset("/a.apk", "Main"))
        assertEquals(1, resets)
    }

    @Test
    fun `process and service are different facts`() = runTest {
        val services = """
            ACTIVITY MANAGER SERVICES (dumpsys activity services)
              User 0 active services:
              * ServiceRecord{3f1c2 u0 com.vendor.cleaner/.service.CleanService}
                intent={act=x cmp=com.vendor.cleaner/.service.CleanService}
              * ServiceRecord{77aa u0 com.vendor.cleaner/com.vendor.cleaner.Other c:com.app}
              * ServiceRecord{1d2 u0 com.vendor.cleaner2/.Foreign}
        """.trimIndent()
        assertEquals(
            listOf("com.vendor.cleaner.service.CleanService", "com.vendor.cleaner.Other"),
            PackageActivity.parseServices(services, "com.vendor.cleaner"),
        )
        assertEquals(emptyList(), PackageActivity.parseServices("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)", "com.a"))

        val shell = FakeShell { if (it.startsWith("pidof")) "812 4511\n" else "  (nothing)" }
        assertEquals(PackageActivity(listOf(812, 4511), emptyList()), PackageActivity.read(shell, PackageName.of("com.vendor.cleaner")))
    }

    @Test
    fun `age of a process`() {
        val list = RunningProcess.parse("  PID     ELAPSED NAME\n    1  2-03:04:05 init\n 4779       01:05 com.a\n bad line\n 12 00:00:09 com.b:push", 1_000_000_000)
        assertEquals(listOf("init", "com.a", "com.b:push"), list.map { it.name })
        assertEquals(1_000_000_000 - (2 * 86_400 + 3 * 3_600 + 4 * 60 + 5) * 1000L, list[0].startMillis)
        assertEquals(1_000_000_000 - 65_000L, list[1].startMillis)
    }

    @Test
    fun `settings are quoted and read back`() = runTest {
        val key = SettingKey("system", "setting.duraspeed.enabled")
        var stored: String? = "1"
        val shell = FakeShell { command ->
            when {
                " get " in command -> "${stored ?: "null"}\n"
                " delete " in command -> { stored = null; "Deleted 1 rows" }
                else -> { stored = "0"; "" }
            }
        }
        assertEquals("1", shell.getSetting(0, key))
        assertTrue(shell.putSetting(0, key, "0"))
        assertEquals("settings put --user 0 system setting.duraspeed.enabled '0'", shell.commands[1].text)
        assertFalse(shell.putSetting(0, key, "5"), "прочитано не то, что записывали")
        assertTrue(shell.putSetting(0, key, null))
        assertFailsWith<IllegalArgumentException> { SettingKey("system", "a; reboot") }
        assertFailsWith<IllegalArgumentException> { SettingKey("other", "a") }
    }
}
