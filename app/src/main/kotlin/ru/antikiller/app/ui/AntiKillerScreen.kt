package ru.antikiller.app.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.antikiller.app.R

internal enum class Tab(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    CONNECTION(R.string.tab_connection, R.drawable.ic_link),
    CODES(R.string.tab_codes, R.drawable.ic_codes),
    KILLERS(R.string.tab_killers, R.drawable.ic_killers),
    JOURNAL(R.string.tab_journal, R.drawable.ic_journal),
}

/** Нижняя панель на телефоне, боковая на планшете, раскладном и в альбомной ориентации. */
@Composable
fun AntiKillerScreen(start: StartViewModel) {
    var chosen by rememberSaveable { mutableStateOf<Tab?>(null) }
    LaunchedEffect(start.requested) {
        chosen = start.requested ?: return@LaunchedEffect
        start.request(null)
    }
    val tab = chosen ?: if (start.opensCodes) Tab.CODES else Tab.CONNECTION
    BoxWithConstraints {
        val wide = maxWidth >= 600.dp
        Scaffold(
            bottomBar = {
                if (!wide) NavigationBar {
                    Tab.entries.forEach {
                        NavigationBarItem(
                            selected = tab == it,
                            onClick = { chosen = it },
                            icon = { Icon(painterResource(it.icon), contentDescription = null) },
                            label = { TabLabel(it.title) },
                        )
                    }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (wide) NavigationRail {
                    Tab.entries.forEach {
                        NavigationRailItem(
                            selected = tab == it,
                            onClick = { chosen = it },
                            icon = { Icon(painterResource(it.icon), contentDescription = null) },
                            label = { TabLabel(it.title) },
                        )
                    }
                }
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        Tab.CONNECTION -> ConnectionScreen()
                        Tab.CODES -> CodesScreen()
                        Tab.KILLERS -> KillersScreen()
                        Tab.JOURNAL -> JournalScreen()
                    }
                }
            }
        }
    }
}

/** Подпись вкладки не переносится посреди слова: при крупном шрифте она становится чуть мельче. */
@Composable
private fun TabLabel(@StringRes title: Int) {
    val style = LocalTextStyle.current
    Text(stringResource(title), maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = style.fontSize))
}
