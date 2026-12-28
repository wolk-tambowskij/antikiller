package ru.antikiller.app

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.codes.CodeEntry
import ru.antikiller.analyzer.codes.CodeExtra
import ru.antikiller.analyzer.codes.CodeIntent
import ru.antikiller.analyzer.codes.CodeSource
import ru.antikiller.analyzer.codes.ExtraKind
import ru.antikiller.analyzer.codes.FoundCode
import ru.antikiller.app.codes.AndroidHandover
import ru.antikiller.app.codes.CodeHandover
import ru.antikiller.app.codes.CodeRun
import ru.antikiller.app.codes.CodeScreens
import ru.antikiller.app.codes.HandoverResult
import ru.antikiller.app.codes.HandoverWay
import ru.antikiller.app.codes.RiskConsent
import ru.antikiller.app.codes.RunOutcome
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Прямой запуск экранов другого приложения. Сами экраны объявлены в манифесте приложения с тестами. */
@RunWith(AndroidJUnit4::class)
class CodeScreensTest {
    private val testApp = instrumentation.context.packageName
    private val open = "android.app.Activity"

    @Test
    fun codeOpensItsScreenWithoutThePhoneApp() {
        val found = FoundCode(testApp, 1, "1234", CodeSource.HIDDEN, opens = CodeIntent(testApp, open))
        val entry = CodeEntry(found, dial = null, known = null, risk = Risk.UNVERIFIED)
        val handover = CodeHandover(AndroidHandover(app, app.graph.codeRunner))
        ActivityScenario.launch(MainActivity::class.java).use {
            assertEquals(HandoverResult.CONSENT_NEEDED, handover.send(entry, HandoverWay.RUN))
            assertFalse(device.wait(Until.hasObject(By.pkg(testApp)), 3_000), "экран открылся без согласия")

            val consent = RiskConsent.givenByOwner(entry, HandoverWay.RUN)
            assertEquals(HandoverResult.DONE, handover.send(entry, HandoverWay.RUN, consent))
            assertTrue(device.wait(Until.hasObject(By.pkg(testApp)), 30_000), "экран не открылся")
            assertEquals(CodeRun(entry.id, RunOutcome.OpenedDirectly(testApp, open)), app.graph.codeRunner.last.value)
            device.pressBack()
        }
    }

    @Test
    fun intentIsRepeatedWhole() {
        val extras = listOf(
            CodeExtra("text", ExtraKind.TEXT, "true"), CodeExtra("flag", ExtraKind.BOOLEAN, "true"),
            CodeExtra("int", ExtraKind.INT, "-1"), CodeExtra("long", ExtraKind.LONG, "5000000000"),
        )
        val opens = CodeIntent(testApp, open, "action", "android_secret_code://1234", listOf("category"), flags = 0x04000001, extras)
        val intent = assertNotNull(CodeScreens(app).find(opens))
        assertEquals(testApp to open, intent.component?.let { it.packageName to it.className })
        assertEquals("action", intent.action)
        assertEquals("1234", intent.data?.host)
        assertEquals(setOf("category"), intent.categories)
        assertEquals(0x14000000, intent.flags, "права на чужие файлы не передаются")
        assertEquals("true", intent.getStringExtra("text"))
        assertEquals(true, intent.getBooleanExtra("flag", false))
        assertEquals(-1, intent.getIntExtra("int", 0))
        assertEquals(5_000_000_000, intent.getLongExtra("long", 0))
    }

    @Test
    fun closedAndMissingScreensAreNotOffered() {
        val screens = CodeScreens(app)
        assertNull(screens.find(CodeIntent(testApp, "android.app.ListActivity")), "закрыт для других приложений")
        assertNull(screens.find(CodeIntent(testApp, "android.app.ExpandableListActivity")), "нужно разрешение")
        assertNull(screens.find(CodeIntent(testApp, "android.app.Missing")))
        assertNull(screens.find(CodeIntent(action = "ru.antikiller.app.NO_SUCH_ACTION")))
    }
}
