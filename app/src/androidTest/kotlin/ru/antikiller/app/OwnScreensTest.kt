package ru.antikiller.app

import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import ru.antikiller.app.killers.OwnScreens
import ru.antikiller.app.killers.PackageState
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Куда ведёт кнопка «Настройки приложения». Экраны объявлены в манифесте приложения с тестами. */
@RunWith(AndroidJUnit4::class)
class OwnScreensTest {
    private val testApp = instrumentation.context.packageName
    private val screens = OwnScreens(app)

    @Test
    fun knownScreenComesFirstAndThenTheRowInPhoneSettings() {
        assertEquals(ComponentName(testApp, "android.app.TabActivity"), find("ru.antikiller.app.test.KNOWN"))
        assertEquals(ComponentName(testApp, "android.app.Activity"), find("ru.antikiller.app.test.MISSING"))
        assertEquals(ComponentName(testApp, "android.app.Activity"), find())
    }

    /** Закрытый экран сам не откроется: если другого нет, ближе всего к нему настройки телефона. */
    @Test
    fun closedScreenIsNotOffered() {
        assertEquals(ComponentName(testApp, "android.app.Activity"), find("ru.antikiller.app.test.CLOSED"))
        val phoneSettings = Intent(Settings.ACTION_SETTINGS).resolveActivity(app.packageManager)
        assertEquals("com.android.settings", phoneSettings.packageName)
        assertNull(screens.find("com.android.shell", PackageState.ENABLED, listOf("ru.antikiller.app.test.KNOWN")), "экран чужого приложения не подходит")
    }

    @Test
    fun appWithoutScreensHasNoSettings() {
        for (state in PackageState.entries) assertNull(screens.find("com.android.shell", state))
        assertNull(screens.find("ru.antikiller.missing", PackageState.MISSING))
    }

    private fun find(vararg known: String) = screens.find(testApp, PackageState.ENABLED, known.toList())
}
