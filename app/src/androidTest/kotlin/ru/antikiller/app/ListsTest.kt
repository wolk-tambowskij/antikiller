package ru.antikiller.app

import android.content.pm.ApplicationInfo
import android.net.Uri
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.app.killers.PackageState
import ru.antikiller.app.killers.PhoneApps
import ru.antikiller.app.lists.AppOpList
import ru.antikiller.app.lists.AppOpSpec
import ru.antikiller.app.lists.BackgroundWork
import ru.antikiller.app.lists.ListOutcome
import ru.antikiller.app.lists.PhoneList
import ru.antikiller.app.lists.PhoneModes
import ru.antikiller.app.report.ServiceCode
import ru.antikiller.app.ui.BackupStep
import ru.antikiller.app.ui.BackupViewModel
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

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

    /** Тумблер «Остановить работу приложения при простое» в сведениях о приложении. */
    @Test
    fun unusedAppsAreLeftAlone() {
        assumeTrue("такая остановка есть с Android 11", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val operation = "AUTO_REVOKE_PERMISSIONS_IF_UNUSED"
        fun mode() = testShell("cmd appops get $name $operation").trim()
        testShell("cmd appops set --uid $name $operation allow")
        open("unused_apps") {
            choose()
            assertTrue("$operation: ignore" in mode(), mode())
            choose()
            assertTrue("$operation: allow" in mode(), mode())
        }
    }

    /** Операции прошивок имён не имеют: они читаются закрытым методом, а до Android 11 командой. */
    @Test
    fun operationIsReadAndChangedByItsNumber() {
        val modes = PhoneModes(app)
        val spec = app.graph.lists.base.lists.filterIsInstance<AppOpSpec>().first { !it.isForUid }
            .copy(operation = RUN_IN_BACKGROUND, mirror = null, selected = "ignore", other = "allow")
        val list = AppOpList(manager, 0, spec, modes)
        try {
            assertTrue(name in runBlocking { list.change(setOf(name), emptySet()) }!!.packages)
            assertTrue("ignore" in testShell("cmd appops get $name RUN_IN_BACKGROUND"))
            assertFalse(name in runBlocking { list.change(emptySet(), setOf(name)) }!!.packages)
        } finally {
            testShell("cmd appops reset $name")
        }
        assertEquals(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R, modes.read(RUN_IN_BACKGROUND) != null)
        assertNull(modes.read("10008"), "вне Xiaomi такой операции нет")
    }

    @Test
    fun listsAreSavedToAFileAndRestored() {
        val lists = app.graph.lists
        val file = File(app.cacheDir, "lists.json")
        val model = BackupViewModel(app)
        fun step(action: () -> Unit): BackupStep = runBlocking {
            model.close()
            action()
            withTimeout(1.minutes) { model.step.filterNotNull().first() }
        }
        testShell("dumpsys deviceidle whitelist +$name")
        reread()
        assertTrue(model.hasMarks())
        assertTrue(step { model.write(Uri.fromFile(file), app.resources.configuration) } is BackupStep.Written)
        assertTrue("\"$name\"" in file.readText())

        testShell("dumpsys deviceidle whitelist -$name")
        reread()
        val preview = step { model.read(Uri.fromFile(file), app.resources.configuration) } as BackupStep.Preview
        assertEquals(setOf(name), preview.plan.edits(isExact = false).getValue(PhoneList.BATTERY).added)
        model.restore(preview, isExact = false)
        val outcomes = runBlocking { withTimeout(1.minutes) { lists.restored.filterNotNull().first() } }
        lists.outcomeShown()
        assertEquals(listOf<ListOutcome>(ListOutcome.Saved(PhoneList.BATTERY, isBuiltIn = false)), outcomes)
        assertTrue("user,$name" in testShell("dumpsys deviceidle whitelist"))
        // Исключение снято в обход приложения: запомненное о нём не должно мешать другим проверкам.
        testShell("dumpsys deviceidle whitelist -$name")

        file.writeText("что-то другое")
        assertEquals(BackupStep.NotOurs, step { model.read(Uri.fromFile(file), app.resources.configuration) })
        assertEquals(BackupStep.NotRead, step { model.read(Uri.fromFile(File(app.cacheDir, "gone")), app.resources.configuration) })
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
            reread()
            app.graph.report.build(app)
        }
        assertTrue(Build.FINGERPRINT in report)
        assertTrue("$ dumpsys duraspeed config" in report)
        assertTrue("settings list global" in report)
        // Имена идут по алфавиту: если есть последнее, список не обрезан.
        val lastService = testShell("service list").trim().lines().last().substringAfter('\t').substringBefore(':')
        assertTrue("deviceidle" in report && Regex("""(^|\s)${Regex.escape(lastService)}(\s|$)""").containsMatchIn(report), "список служб: $lastService")
        val own = app.packageManager.getInstalledApplications(0).filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }.map { it.packageName } - app.packageName
        assertEquals(emptyList(), own.filter { Regex("""(?<![\w.])${Regex.escape(it)}(?!\w)""").containsMatchIn(report) })
    }

    /**
     * После подключения приложение само читает списки. Чтение, которое началось до изменений теста, о них не
     * знает, поэтому нужно следующее за ним.
     */
    private fun reread() = runBlocking { repeat(2) { assertTrue(app.graph.lists.refresh().await(), "нет подключения") } }

    private fun vendorList() = testShell("settings get system $VENDOR").trim()

    private fun open(list: String, block: () -> Unit) {
        reread()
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

        /** Номер один и тот же с Android 8. */
        const val RUN_IN_BACKGROUND = "63"
    }
}
