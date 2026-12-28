package ru.antikiller.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LaunchTest {
    @get:Rule
    val screen = createAndroidComposeRule<MainActivity>()

    @Test
    fun startsAndSwitchesTabs() {
        screen.onNodeWithTag("status").assertIsDisplayed()
        screen.onNodeWithText(screen.activity.getString(R.string.tab_journal)).performClick()
        screen.onNodeWithText(screen.activity.getString(R.string.journal_privacy)).assertIsDisplayed()
        screen.activityRule.scenario.recreate()
        screen.onNodeWithText(screen.activity.getString(R.string.journal_privacy)).assertIsDisplayed()
    }
}
