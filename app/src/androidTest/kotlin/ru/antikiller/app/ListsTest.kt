package ru.antikiller.app

import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.PowerManager
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.PhoneApps
import ru.antikiller.app.lists.BackgroundWork
import ru.antikiller.app.lists.PhoneList
import ru.antikiller.app.report.ServiceCode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Списки исключений на настоящем Android. Подключение то же, что в [TcpConnectionTest]. */
@RunWith(AndroidJUnit4::class)
class ListsTest {
    @get:Rule
    val screen = createEmptyComposeRule()

    private val manager get() = app.graph.connection.manager
    private val work get() = BackgroundWork(manager, 0)

    /** Системное приложение, которому исключения ни к чему. */
    private val name by lazy {
        listOf("com.android.egg", "com.android.wallpaper.livepicker", "com.android.dreams.basic").first { PhoneApps(app).state(it) == PackageState.ENABLED }
    }

    @Before
    fun connect() {
        app.graph.preferences.preferredMethod = MethodKind.ADB_TCP
        allowingDebugging { runBlocking { manager.connect(interactive = true) } }
        testShell("dumpsys deviceidle whitelist -$name")
        testShell("settings delete system $VENDOR")
        runBlocking { app.graph.killers.refresh().await() }
    }

    @After
    fun disconnect() {
        manager.disconnect()
        app.graph.preferences.preferredMethod = null
        testShell("settings delete system $VENDOR")
    }

    @Test
    fun batteryExceptionIsAddedAndRemoved() {
        // Работа в фоне запрещена заранее: после снятия исключения запрет должен вернуться.
        assertTrue(runBlocking { work.set(name, "ignore") })
        try {
            open(PhoneList.BATTERY) {
                choose()
                assertTrue("user,$name" in testShell("dumpsys deviceidle whitelist"))
                assertTrue(app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(name))
                assertTrue(runBlocking { work.mode(name) } in setOf(BackgroundWork.ALLOW, BackgroundWork.DEFAULT))

                choose()
                assertFalse("user,$name" in testShell("dumpsys deviceidle whitelist"))
                assertEquals("ignore", runBlocking { work.mode(name) })
            }
        } finally {
            runBlocking { work.set(name, "default") }
        }
    }

    @Test
    fun vendorListKeepsWhatIsNotOnThePhone() {
        testShell("settings put system $VENDOR com.gone.app;0#com.vendor.service:remote;1")
        open(VENDOR) {
            waitFor("com.gone.app")
            choose()
            assertEquals("com.gone.app;0#com.vendor.service:remote;1#$name;0", vendorList())

            screen.onNodeWithTag("apps").performScrollToNode(hasText(app.getString(R.string.list_reset)))
            screen.onNodeWithText(app.getString(R.string.list_reset)).performClick()
            confirm(R.string.list_reset)
            assertEquals("null", vendorList())
        }
    }

    /** Код системных служб на настоящем телефоне читается без подключения. */
    @Test
    fun systemServiceIsDescribedByItsCode() {
        val lines = runBlocking { ServiceCode(app).outline("deviceidlecontroller", "com.android.settings") }
        assumeTrue("в этом образе Android код служб хранится отдельно", lines.none { "services.jar" in it && it.endsWith("no code") })
        assertTrue(lines.any { it.startsWith("/system/framework/services.jar  ") }, lines.take(3).toString())
        assertTrue(lines.any { it.startsWith("  addPowerSaveWhitelistApp(String): ") }, "${lines.size}")
        assertTrue(lines.any { "enforceCallingOrSelfPermission" in it })
    }

    @Test
    fun reportHasNoAppsOfTheOwner() {
        val report = runBlocking {
            app.graph.lists.refresh().await()
            app.graph.report.build(app)
        }
        assertTrue(Build.FINGERPRINT in report)
        assertTrue("$ dumpsys duraspeed config" in report)
        assertTrue("settings list global" in report)
        assertTrue("deviceidle" in report, "список служб")
        val own = app.packageManager.getInstalledApplications(0).filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }.map { it.packageName } - app.packageName
        assertEquals(emptyList(), own.filter { Regex("""(?<![\w.])${Regex.escape(it)}(?!\w)""").containsMatchIn(report) })
    }

    private fun vendorList() = testShell("settings get system $VENDOR").trim()

    private fun open(list: String, block: () -> Unit) {
        runBlocking { app.graph.lists.refresh().await() }
        ActivityScenario.launch(MainActivity::class.java).use {
            screen.onNodeWithText(app.getString(R.string.tab_killers)).performClick()
            screen.waitUntil(60_000) { screen.onAllNodes(hasTestTag("killers")).fetchSemanticsNodes().isNotEmpty() }
            screen.onNodeWithTag("killers").performScrollToNode(hasTestTag("lists"))
            screen.waitUntil(60_000) { screen.onAllNodes(hasTestTag("list:$list")).fetchSemanticsNodes().isNotEmpty() }
            screen.onNodeWithTag("list:$list").performClick()
            screen.waitUntil(60_000) { screen.onAllNodes(hasTestTag("app-search")).fetchSemanticsNodes().isNotEmpty() }
            block()
        }
    }

    /** Находит приложение поиском на вкладке системных, меняет отметку и сохраняет. */
    private fun choose() {
        screen.waitUntil(60_000) { screen.onAllNodes(hasTestTag("app-search")).fetchSemanticsNodes().isNotEmpty() }
        screen.onNodeWithTag("app-search").performTextReplacement(name)
        val tab = app.getString(R.string.list_system, 1)
        waitFor(tab)
        screen.onNodeWithText(tab).performClick()
        screen.waitUntil(60_000) { screen.onAllNodes(hasTestTag("app:$name") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        screen.onNodeWithTag("apps").performScrollToNode(hasTestTag("app:$name"))
        screen.onNodeWithTag("app:$name").performClick()
        val save = hasText(app.getString(R.string.list_save)) and isEnabled()
        screen.waitUntil(60_000) { screen.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        screen.onNode(save).performClick()
        confirm(R.string.list_save)
    }

    private fun confirm(button: Int) {
        screen.onNode(hasText(app.getString(button)) and hasAnyAncestor(isDialog())).performClick()
        waitFor(app.getString(R.string.list_saved_title))
        screen.onNodeWithText(app.getString(R.string.action_ok)).performClick()
    }

    private fun waitFor(text: String) = screen.waitUntil(60_000) { screen.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private companion object {
        const val VENDOR = "pri_morning_kill_white"
    }
}
