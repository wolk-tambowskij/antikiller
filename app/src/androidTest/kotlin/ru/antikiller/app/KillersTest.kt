package ru.antikiller.app

import android.app.Notification
import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote
import ru.antikiller.adb.system.KillKind
import ru.antikiller.adb.system.KillReader
import ru.antikiller.adb.system.ProcessLimit
import ru.antikiller.adb.system.ProcessLimitControl
import ru.antikiller.app.killers.DisableConsent
import ru.antikiller.app.killers.DisableWay
import ru.antikiller.app.killers.KillerCenter
import ru.antikiller.app.killers.KillerOutcome
import ru.antikiller.app.killers.KillerWork
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.PhoneApps
import ru.antikiller.app.killers.SetProcessLimit
import ru.antikiller.app.shell.ProcessLimitReset
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** Действия с киллерами на настоящем Android. Подключение то же, что в [TcpConnectionTest]. */
@RunWith(AndroidJUnit4::class)
class KillersTest {
    @get:Rule
    val screen = createEmptyComposeRule()

    private val manager get() = app.graph.connection.manager
    private val killers get() = app.graph.killers
    private val limits get() = ProcessLimitControl(manager)

    @Before
    fun connect() {
        app.graph.preferences.preferredMethod = MethodKind.ADB_TCP
        allowingDebugging { runBlocking { manager.connect(interactive = true) } }
        runBlocking {
            // Прерванная проверка могла оставить лимит.
            if (limits.read()?.override != null) limits.reset(app.applicationInfo.sourceDir, ProcessLimitReset::class.java.name)
            // После подключения приложение читает телефон само. Пусть закончит, иначе оно увидит то, что было до изменений теста.
            killers.refresh().await()
        }
    }

    @After
    fun disconnect() {
        manager.disconnect()
        app.graph.preferences.preferredMethod = null
    }

    /** Приёмка этапа 4: скрытый лимит снимается кнопкой, без захода в настройки. */
    @Test
    fun hiddenProcessLimitIsResetWithTheButton() {
        val factory = runBlocking { limits.read()!! }
        assertNull(factory.override)
        val limited = limitTo18()
        assertEquals(18, limited.override)
        assertEquals(18, limited.current)
        assertTrue(limited.isHidden)
        runBlocking { killers.refresh().await() }

        ActivityScenario.launch(MainActivity::class.java).use {
            open()
            waitFor(app.getString(R.string.limit_hidden_title, 18))
            waitUntilEnabled(app.getString(R.string.limit_reset))
            screen.onNodeWithText(app.getString(R.string.limit_reset)).performScrollTo().performClick()
            waitFor(app.getString(R.string.limit_gone_title))
            screen.onNodeWithText(app.getString(R.string.action_ok)).performClick()
            waitFor(app.getString(R.string.limit_none, factory.current))
        }
        assertEquals(factory, runBlocking { limits.read() })
    }

    @Test
    fun systemAppIsDisabledRemovedAndBroughtBack() {
        val name = HARMLESS.first { PhoneApps(app).state(it) == PackageState.ENABLED }
        assertEquals(KillerOutcome.Changed(name, PackageState.DISABLED), disable(name, DisableWay.DISABLE))
        assertTrue("package:$name" in testShell("pm list packages -d --user 0").lines())
        assertEquals(PackageState.DISABLED, PhoneApps(app).state(name))
        assertTrue(killers.status.value!!.isRebootNeeded)

        assertEquals(KillerOutcome.Changed(name, PackageState.REMOVED), disable(name, DisableWay.REMOVE))
        assertTrue("package:$name" !in testShell("pm list packages --user 0").lines())
        assertEquals(PackageState.REMOVED, PhoneApps(app).state(name))

        assertEquals(KillerOutcome.Changed(name, PackageState.ENABLED), after { killers.enable(name) })
        assertTrue("package:$name" in testShell("pm list packages -e --user 0").lines())
        assertEquals(PackageState.ENABLED, PhoneApps(app).state(name))
    }

    /** Замечания к 0.1.5: запущенный процесс отключённого приложения виден сразу, а удаление предлагается независимо от процесса. */
    @Test
    fun processOfDisabledAppIsVisible() {
        val name = HARMLESS.first { PhoneApps(app).state(it) == PackageState.ENABLED }
        assertEquals(KillerOutcome.Changed(name, PackageState.DISABLED), disable(name, DisableWay.DISABLE))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                open()
                runBlocking { killers.refresh().await() }
                val card = hasTestTag("killer:$name")
                fun waitOnCard(text: Int) = screen.waitUntil(60_000) {
                    screen.onAllNodes(hasAnyAncestor(card) and hasText(app.getString(text)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
                screen.onNodeWithTag("killers").performScrollToNode(card)
                waitOnCard(R.string.process_absent)
                screen.onNode(card).performClick()
                waitOnCard(R.string.killer_remove)

                // Процесс с именем приложения: сама система отключённое приложение на эмуляторе не запускает.
                val process = "(exec -a $name /system/bin/sh -c 'sleep 60; :') </dev/null >/dev/null 2>&1 &"
                runBlocking {
                    manager.run(ShellCommand.change(process))
                    killers.refresh().await()
                }
                assertEquals(1, killers.status.value!!.checks[name]!!.pids.size)
                waitOnCard(R.string.process_running)
                waitOnCard(R.string.killer_remove)
                waitOnCard(R.string.stop_hint)

                // Этот процесс запустил не Android, поэтому команда его не завершит. Об этом и должно быть сказано.
                val button = app.getString(R.string.killer_stop_process)
                waitUntilEnabled(button)
                screen.onNodeWithTag("killers").performScrollToNode(hasText(button))
                screen.onNodeWithText(button).performScrollTo().performClick()
                waitFor(app.getString(R.string.not_changed_title))
                screen.onNode(hasText(app.getString(R.string.process_stays), substring = true)).assertExists()
                screen.onNode(hasAnyAncestor(hasTestTag("outcome")) and hasText(app.getString(R.string.action_cancel))).performClick()
                assertEquals(1, killers.status.value!!.checks[name]!!.pids.size)
            }
        } finally {
            assertEquals(KillerOutcome.Changed(name, PackageState.ENABLED), after { killers.enable(name) })
        }
    }

    /** Настоящий процесс завершается, а отметка «остановлено» после возврата не остаётся. */
    @Test
    fun processIsEndedOnRequest() {
        val name = WITH_SCREEN.first { app.packageManager.getLaunchIntentForPackage(it) != null }
        fun pid() = testShell("pidof $name").trim()
        testShell("am start -W -n ${app.packageManager.getLaunchIntentForPackage(name)!!.component!!.flattenToString()}")
        testShell("input keyevent HOME")
        assertNotEquals("", pid())
        assertEquals(KillerOutcome.ProcessStopped(name), after { killers.stopProcess(name) })
        assertEquals("", pid())
        assertEquals(KillerOutcome.Forbidden("com.android.systemui"), after { killers.stopProcess("com.android.systemui") })
        assertNotEquals("", testShell("pidof com.android.systemui").trim())

        fun isStopped() = app.packageManager.getApplicationInfo(name, 0).flags and ApplicationInfo.FLAG_STOPPED != 0
        assertTrue(isStopped())
        assertEquals(KillerOutcome.Changed(name, PackageState.DISABLED), disable(name, DisableWay.DISABLE))
        assertEquals(KillerOutcome.Changed(name, PackageState.ENABLED), after { killers.enable(name) })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) assertEquals(false, isStopped())
    }

    /** Прошивка вернула и приложение, и лимит: об этом сообщают уведомления, а лимит снимает кнопка в одном из них. */
    @Test
    fun whatTheFirmwareBroughtBackIsReported() {
        val name = HARMLESS.first { PhoneApps(app).state(it) == PackageState.ENABLED }
        assertEquals(KillerOutcome.Changed(name, PackageState.DISABLED), disable(name, DisableWay.DISABLE))
        limitTo18()
        assertTrue(after { killers.resetLimit() } is KillerOutcome.LimitGone)

        testShell("pm enable --user 0 $name")
        limitTo18()
        val watch = app.graph.scope.launch { app.graph.killerWatch.checkAfterBoot() }
        try {
            val problem = notification(app.getString(R.string.watch_problem_title))
            assertTrue(problem.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains(name))
            val limit = notification(app.getString(R.string.watch_limit_title))
            assertEquals(app.getString(R.string.limit_reset), limit.actions.single().title)
            limit.actions.single().actionIntent.send()
            notification(app.getString(R.string.limit_gone_title))
            assertNull(runBlocking { limits.read()!!.override })
            assertEquals(PackageState.ENABLED, PhoneApps(app).state(name), "без нажатия ничего не отключается")
            killers.keepEnabled(name)
            runBlocking { withTimeout(1.minutes) { killers.status.filterNotNull().first { it.cameBack.isEmpty() } } }
        } finally {
            watch.cancel()
            notifications.cancelAll()
        }
    }

    @Test
    fun appsThePhoneNeedsCannotBeDisabled() {
        val needed = PhoneApps(app).inUse()
        assertTrue(app.packageName in needed)
        assertNotEquals(emptySet(), needed - app.packageName - "com.android.settings", "лаунчер и клавиатура не найдены")
        for (name in needed + "com.android.systemui" + "com.android.phone") {
            assertEquals(KillerOutcome.Forbidden(name), disable(name, DisableWay.DISABLE), name)
            assertEquals(PackageState.ENABLED, PhoneApps(app).state(name), name)
        }
    }

    /** Формат журнала завершений у каждой версии Android свой, поэтому остановка настоящая. */
    @Test
    fun forceStopIsFoundInTheLog() = runBlocking {
        manager.run(ShellCommand.change("am start -W -a android.settings.SETTINGS"))
        val since = System.currentTimeMillis()
        manager.run(ShellCommand.change("am force-stop com.android.settings"))
        val kills = withTimeout(1.minutes) {
            generateSequence { runBlocking { KillReader(manager, bootTimeMillis = 0).read().kills.filter { it.timeMillis >= since - 1_000 } } }
                .first { found -> found.any { it.victim == "com.android.settings" } }
        }
        assertEquals(KillKind.FORCE_STOP, kills.first { it.victim == "com.android.settings" }.kind)
    }

    @Test
    fun searchReadsSystemAppsAndFinishes() {
        ActivityScenario.launch(MainActivity::class.java).use {
            open()
            val button = app.getString(if (killers.status.value?.code?.isComplete == true) R.string.codes_rescan else R.string.killers_scan)
            waitFor(button)
            startSearch(button)
            waitForSearch(killers)
            waitFor(app.getString(R.string.codes_rescan))
            screen.onNodeWithTag("killers").performScrollToNode(hasTestTag("killers-end"))
        }
        // Заводской образ Android без фирменных киллеров: ложных находок по коду быть не должно.
        assertEquals(emptyList(), killers.status.value!!.code.reports.filter { it.code != null }.map { it.packageName })
    }

    /** Связь пропала, пока приложение искало: найденное в коде всё равно должно появиться на экране. */
    @Test
    fun searchResultIsShownWithoutTheConnection() {
        val offline = KillerCenter(app, app.graph.scope) {
            object : ShellExecutor {
                override suspend fun run(command: ShellCommand) = throw ShellException.ConnectionLost(null)
                override suspend fun stream(command: ShellCommand, onLine: (String) -> Unit) = run(command)
            }
        }
        // Как в приложении: на экране уже что-то есть.
        runBlocking { offline.load() }
        offline.scan()
        waitForSearch(offline)
    }

    /** Пока приложение читает телефон, кнопки нет, и нажатие в тот миг, когда она исчезает, теряется. */
    private fun startSearch(button: String) = screen.waitUntil(60_000) {
        try {
            screen.onNodeWithText(button).performScrollTo().performClick()
        } catch (_: AssertionError) {
            // Кнопка исчезла: либо поиск уже начался, либо телефон ещё читается.
        }
        killers.work.value is KillerWork.Scanning || killers.status.value?.code?.isComplete == true
    }

    private fun waitForSearch(center: KillerCenter) = runBlocking {
        val status = withTimeoutOrNull(4.minutes) { center.status.filterNotNull().first { it.code.isComplete } }
        assertNotNull(status, "поиск не закончился: ${center.work.value}, подключение ${manager.state.value}")
    }

    private val notifications get() = app.getSystemService(NotificationManager::class.java)

    private fun notification(title: String): Notification = runBlocking {
        withTimeout(2.minutes) {
            var found: Notification? = null
            while (found == null) {
                found = notifications.activeNotifications.map { it.notification }
                    .firstOrNull { it.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == title }
                delay(500)
            }
            found
        }
    }

    private fun limitTo18(): ProcessLimit {
        val classpath = "${app.applicationInfo.sourceDir}:${instrumentation.context.applicationInfo.sourceDir}"
        val command = "CLASSPATH=${shellQuote(classpath)} app_process /system/bin ${SetProcessLimit::class.java.name} 18"
        return runBlocking { manager.run(ShellCommand.change(command)); limits.read()!! }
    }

    private fun open() = screen.onNodeWithText(app.getString(R.string.tab_killers)).performClick()

    private fun waitFor(text: String) = screen.waitUntil(60_000) { screen.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun waitUntilEnabled(text: String) = screen.waitUntil(60_000) {
        screen.onAllNodes(hasText(text) and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun disable(name: String, way: DisableWay) = after { killers.disable(name, way, DisableConsent.givenByOwner(name, way)) }

    private fun after(action: () -> Unit): KillerOutcome = runBlocking {
        killers.outcomeShown()
        action()
        withTimeout(2.minutes) { killers.outcome.filterNotNull().first() }.also { killers.outcomeShown() }
    }

    private companion object {
        /** Системные приложения, без которых эмулятор ничего не теряет. */
        val WITH_SCREEN = listOf("com.android.deskclock", "com.google.android.deskclock", "com.android.calculator2", "com.android.gallery3d", "com.android.camera2", "com.android.documentsui")
        val HARMLESS = listOf("com.android.wallpaper.livepicker", "com.android.dreams.basic", "com.android.egg", "com.android.printspooler")
    }
}
