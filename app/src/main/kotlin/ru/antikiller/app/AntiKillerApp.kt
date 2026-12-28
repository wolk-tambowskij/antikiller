package ru.antikiller.app

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.key.StrictKeyStore
import ru.antikiller.adb.platform.DebuggingSettings
import ru.antikiller.app.connection.ConnectionController
import java.io.File

class AntiKillerApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

/** Всё, что живёт столько же, сколько процесс приложения. */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val preferences = AppPreferences(app)
    val journal = CommandJournal(File(app.filesDir, "journal.jsonl"))

    /** Подключается к Kadb до первого сопряжения, иначе ключ остался бы только в памяти. */
    val keyStore = StrictKeyStore(File(app.filesDir, "adb/adb_key")).apply { install() }
    val debugging = DebuggingSettings(app)
    val connection = ConnectionController(app, this)
}

val Context.graph: AppGraph get() = (applicationContext as AntiKillerApp).graph
