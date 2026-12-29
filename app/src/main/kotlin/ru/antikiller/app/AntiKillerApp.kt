package ru.antikiller.app

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import ru.antikiller.adb.connect.ConnectionState
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.key.StrictKeyStore
import ru.antikiller.adb.platform.DebuggingSettings
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.app.codes.CodeBook
import ru.antikiller.app.codes.CodeRunner
import ru.antikiller.app.codes.CodeScanner
import ru.antikiller.app.connection.ConnectionController
import ru.antikiller.app.killers.KillerCenter
import ru.antikiller.app.killers.KillerWatch
import ru.antikiller.app.killers.SwitchState
import ru.antikiller.app.lists.ListCenter
import ru.antikiller.app.report.FirmwareReport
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
    val codes = CodeScanner(app, scope, ::readyShell)
    val codeBook = CodeBook(app)
    val codeRunner = CodeRunner(app, scope, ::readyShell)

    val killers = KillerCenter(app, scope, ::readyShell)
    val lists = ListCenter(app, scope, ::readyShell) { killers.status.value?.mechanisms?.get(it) == SwitchState.OFF }
    val killerWatch = KillerWatch(app, killers, lists)
    val report = FirmwareReport(app, this, ::readyShell)

    init {
        // Журналы завершений короткие: читаем их при каждом подключении.
        scope.launch {
            connection.manager.state.map { it is ConnectionState.Connected }.distinctUntilChanged().filter { it }.collect {
                killers.refresh().await()
                lists.refresh()
            }
        }
        // Список DuraSpeed зависит от того, включён ли сам DuraSpeed.
        scope.launch { killers.status.mapNotNull { it?.mechanisms }.distinctUntilChanged().drop(1).collect { lists.refresh() } }
    }

    /** Готовое подключение. Само подключаться ради кодов и киллеров приложение не должно. */
    private fun readyShell(): ShellExecutor? = connection.manager.takeIf { it.state.value is ConnectionState.Connected }
}

val Context.graph: AppGraph get() = (applicationContext as AntiKillerApp).graph
