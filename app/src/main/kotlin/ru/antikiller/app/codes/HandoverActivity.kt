package ru.antikiller.app.codes

import android.app.Activity
import android.os.Bundle
import ru.antikiller.app.graph

/** Прозрачный экран на время передачи кода «Телефону»: зачем он нужен, сказано в [CodeRunner]. */
class HandoverActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!graph.codeRunner.onScreenOpened()) finish()
    }

    override fun onStop() {
        super.onStop()
        graph.codeRunner.onScreenCovered()
        finish()
    }
}
