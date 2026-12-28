package ru.antikiller.app.codes

import org.junit.Test
import kotlin.test.assertEquals

class FocusedWindowTest {

    @Test
    fun `windows with focus are read from dumpsys`() {
        val text = """
            |  mCurrentFocus=null
            |  mCurrentFocus=Window{aaa8ab0 u0 com.google.android.dialer/com.android.dialer.main.impl.MainActivity}
            |  mCurrentFocus=Window{c2895c4 u10 com.android.settings/.Settings${'$'}TestingSettingsActivity}
            |  mCurrentFocus=Window{1b2 u0 NotificationShade}
        """.trimMargin()
        assertEquals(
            listOf(
                FocusedWindow("aaa8ab0", "com.google.android.dialer", "com.android.dialer.main.impl.MainActivity"),
                FocusedWindow("c2895c4", "com.android.settings", "com.android.settings.Settings\$TestingSettingsActivity"),
            ),
            FocusedWindow.parse(text),
        )
    }
}
