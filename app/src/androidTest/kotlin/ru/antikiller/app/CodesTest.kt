package ru.antikiller.app

import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.analyzer.codes.CodeSource
import ru.antikiller.app.codes.AndroidHandover
import java.util.regex.Pattern
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Поиск кодов в системном образе и передача их в настоящую звонилку. */
@RunWith(AndroidJUnit4::class)
class CodesTest {
    @get:Rule
    val screen = createAndroidComposeRule<MainActivity>()

    private val codes get() = screen.activity.graph.codes

    @Before
    fun scan() {
        click(R.string.tab_codes)
        // Кнопка зависит от того, остался ли результат от прошлого поиска.
        screen.waitUntil(WAIT_MS) { isShown(R.string.codes_scan) || isShown(R.string.codes_rescan) }
        if (codes.result.value?.isComplete != true) {
            click(if (isShown(R.string.codes_scan)) R.string.codes_scan else R.string.codes_rescan)
        }
        screen.waitUntil(SCAN_MS) { codes.result.value?.isComplete == true && isShown(R.string.codes_rescan) }
    }

    @Test
    fun findsCodesOfSystemApps() {
        val result = assertNotNull(codes.result.value)
        assertTrue(result.isComplete)
        val found = result.reports.flatMap { it.codes }
        val settings = found.single { it.packageName == "com.android.settings" && it.code == "4636" }
        assertEquals(CodeSource.DECLARED, settings.source)
        assertTrue(result.reports.none { it.packageName == screen.activity.packageName }, "в списке только системные приложения")

        // Второй поиск берёт готовое: приложения не изменились.
        click(R.string.codes_rescan)
        screen.waitUntil(SCAN_MS) { codes.progress.value == null }
        assertEquals(result.reports.map { it.packageName to it.codes }, codes.result.value?.reports?.map { it.packageName to it.codes })
    }

    @Test
    fun harmlessCodeGoesToTheDialer() {
        assumeTrue("нет звонилки", AndroidHandover(screen.activity).hasDialer)
        expand("*#06#")
        click(R.string.code_to_dialer)
        assertDialer("*#06#")
    }

    @Test
    fun riskyCodeNeedsConsentEveryTime() {
        assumeTrue("нет звонилки", AndroidHandover(screen.activity).hasDialer)
        expand("4636")
        repeat(2) {
            click(R.string.code_to_dialer)
            screen.onNodeWithTag("warning").assertIsDisplayed()
            inDialog(R.string.code_to_dialer).assertIsNotEnabled()
            closeForeignError()
            device.pressBack()
            screen.waitUntil(WAIT_MS) {
                // «Назад» могло достаться системному окну вместо предупреждения.
                if (closeForeignError()) device.pressBack()
                screen.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }
        }
        assertEquals(screen.activity.packageName, device.currentPackageName, "«Назад» отменяет передачу")

        click(R.string.code_to_dialer)
        inDialog(R.string.warning_understood).performClick()
        inDialog(R.string.code_to_dialer).assertIsEnabled().performClick()
        assertDialer("*#*#4636#*#*")
    }

    private fun expand(code: String) {
        screen.onNodeWithTag("codes").performScrollToNode(hasTestTag("code:$code"))
        screen.onNodeWithTag("code:$code").performClick()
        screen.onNodeWithTag("codes").performScrollToNode(hasText(text(R.string.code_to_dialer)))
    }

    private fun assertDialer(expected: String) {
        val field = By.res(Pattern.compile(".*:id/digits"))
        val deadline = SystemClock.uptimeMillis() + WAIT_MS
        var digits = device.findObject(field)
        while (digits == null && SystemClock.uptimeMillis() < deadline) {
            closeForeignError()
            digits = device.wait(Until.findObject(field), POLL_MS)
        }
        assertEquals(expected, assertNotNull(digits, "звонилка не открылась").text)
        device.pressHome()
    }

    /**
     * Закрывает окно «… не отвечает» от перегруженной системы эмулятора. Если не отвечает сам
     * AntiKiller, окно остаётся, и тест падает.
     */
    private fun closeForeignError(): Boolean {
        val title = device.findObject(By.res("android:id/alertTitle"))?.text ?: return false
        if (text(R.string.app_name) in title) return false
        val wait = device.findObject(By.res("android:id/aerr_wait")) ?: return false
        wait.click()
        // Пока окно закрывается, нажатия достаются ему.
        device.wait(Until.gone(By.res("android:id/aerr_wait")), WAIT_MS)
        device.waitForIdle()
        return true
    }

    private fun inDialog(id: Int) = screen.onNode(hasText(text(id)) and hasAnyAncestor(isDialog()))

    private fun isShown(id: Int) = screen.onAllNodes(hasText(text(id))).fetchSemanticsNodes().isNotEmpty()

    private fun click(id: Int) = screen.onNodeWithText(text(id)).performClick()

    private fun text(id: Int) = screen.activity.getString(id)

    private companion object {
        const val SCAN_MS = 300_000L
        const val WAIT_MS = 30_000L
        const val POLL_MS = 2_000L
    }
}
