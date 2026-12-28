package ru.antikiller.app.codes

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.telecom.TelecomManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote
import ru.antikiller.analyzer.codes.CodeEntry
import java.util.concurrent.atomic.AtomicReference

/** Последний выполненный код ([CodeEntry.id]) и чем это закончилось. */
data class CodeRun(val id: String, val outcome: RunOutcome)

sealed interface RunOutcome {
    data object InProgress : RunOutcome

    /** «Телефон» не открылся. */
    data object NotPassed : RunOutcome

    /** Код передан, а посмотреть, что из этого вышло, можно только с подключением. */
    data object Unchecked : RunOutcome

    data object NoNewScreen : RunOutcome
    data class Opened(val packageName: String, val className: String) : RunOutcome

    /** Экран открыт самим AntiKiller, код не набирался. */
    data class OpenedDirectly(val packageName: String, val className: String) : RunOutcome
}

/**
 * Выполняет код. Если он только открывает экран, доступный другим приложениям, экран открывается
 * сразу ([CodeScreens]). Остальные коды выполняет приложение «Телефон», как если бы их набрали на
 * клавиатуре: код рассылает системный вызов, который Android принимает только от «Телефона».
 *
 * Номер, полученный от другого приложения, «Телефон» намеренно не выполняет: код ждёт в поле, а
 * кнопка вызова отправляет его оператору как USSD. Пометка «номер от другого приложения» снимается,
 * когда поле очищается, а очищает его «Телефон» перед каждым следующим переданным номером. Поэтому
 * номеров передаётся два: сначала код без последнего знака, который сам ничего не значит, а затем
 * код целиком. Второй раз передаётся другой текст: одинаковый «Телефон» пропускает.
 *
 * Проверено на Google Phone 227. «Телефон» из AOSP очищает поле иначе, и код в нём остаётся ждать.
 *
 * Android запрещает открывать экраны из фона, а перед второй передачей на экране уже «Телефон».
 * Разрешение действует ещё десять секунд после открытия своего экрана, ради него и нужен
 * [HandoverActivity]. С подключением вторую передачу делает shell, на него запрет не действует.
 */
class CodeRunner(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Готовое подключение или null. */
    private val shell: () -> ShellExecutor?,
) {
    private class Waiting(val id: String, val number: String)

    private val screens = CodeScreens(context)
    private val waiting = AtomicReference<Waiting?>()

    @Volatile
    private var covered = CompletableDeferred<Unit>()
    private var job: Job? = null

    private val mutableLast = MutableStateFlow<CodeRun?>(null)
    val last: StateFlow<CodeRun?> = mutableLast

    val hasPhoneApp: Boolean get() = dial("*#06#").resolveActivity(context.packageManager) != null

    fun canRun(entry: CodeEntry): Boolean = numberOf(entry) != null || entry.found.opens?.let(screens::find) != null

    /** Вызывает только [CodeHandover]: проверка согласия стоит там. */
    internal fun start(entry: CodeEntry): Boolean {
        // Передача прежнего кода не должна вклиниться в новую.
        job?.cancel()
        waiting.set(null)
        val screen = entry.found.opens?.let(screens::find)
        if (screen != null && open(screen)) {
            val name = screen.component!!
            mutableLast.value = CodeRun(entry.id, RunOutcome.OpenedDirectly(name.packageName, name.className))
            return true
        }
        waiting.set(Waiting(entry.id, numberOf(entry) ?: return false))
        context.startActivity(Intent(context, HandoverActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    private fun numberOf(entry: CodeEntry): String? = entry.dial?.text?.takeIf { hasPhoneApp && NUMBER.matches(it) }

    /** Экран передачи открылся. false: передавать нечего. */
    internal fun onScreenOpened(): Boolean {
        val (id, number) = waiting.getAndSet(null)?.let { it.id to it.number } ?: return false
        covered = CompletableDeferred()
        val isOpen = openPhone(number.dropLast(1))
        mutableLast.value = CodeRun(id, if (isOpen) RunOutcome.InProgress else RunOutcome.NotPassed)
        if (isOpen) job = scope.launch {
            // На разделённом экране «Телефон» ничего не закроет, а разрешение Android скоро истечёт.
            withTimeoutOrNull(COVER_MS) { covered.await() }
            val outcome = finish(number, readyAt = SystemClock.elapsedRealtime() + SETTLE_MS)
            ensureActive()
            mutableLast.value = CodeRun(id, outcome)
        }
        return isOpen
    }

    /** Экран передачи закрыт «Телефоном»: тот уже нарисовал себя с первым номером. */
    internal fun onScreenCovered() {
        covered.complete(Unit)
    }

    private suspend fun finish(number: String, readyAt: Long): RunOutcome {
        val shell = shell()
        if (shell != null) try {
            return finish(number, readyAt, shell)
        } catch (e: ShellException) {
            // Повторять вслепую нельзя: код мог уже выполниться.
            if (e.outcomeUnknown) return RunOutcome.Unchecked
        }
        waitUntil(readyAt)
        openPhone(number)
        return RunOutcome.Unchecked
    }

    private suspend fun finish(number: String, readyAt: Long, shell: ShellExecutor): RunOutcome {
        val before = focus(shell)
        waitUntil(readyAt)
        val target = phoneApp()?.let(PackageName::parse)?.let { " -p ${shellQuote(it.value)}" }.orEmpty()
        val address = shellQuote(address(number).toString())
        val result = shell.run(ShellCommand.change("am start -a ${Intent.ACTION_DIAL} -f $PHONE_FLAGS$target -d $address"))
        if (result.exitCode != 0 || "Error:" in result.allOutput) {
            openPhone(number)
            return RunOutcome.Unchecked
        }
        // Дальше команды только читают, и обрыв связи уже ничего не испортит.
        return try {
            if (before.isEmpty()) RunOutcome.Unchecked else opened(shell, before.map { it.id })
        } catch (_: ShellException) {
            RunOutcome.Unchecked
        }
    }

    private suspend fun waitUntil(time: Long) = delay(time - SystemClock.elapsedRealtime())

    private suspend fun opened(shell: ShellExecutor, before: List<String>): RunOutcome {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).resolveActivity(context.packageManager)?.packageName
        repeat(CHECKS) {
            delay(CHECK_MS)
            val now = focus(shell).firstOrNull { it.id !in before } ?: return@repeat
            // Владелец сам ушёл из «Телефона»: дальше смотреть не на что.
            if (now.packageName == context.packageName || now.packageName == home) return RunOutcome.NoNewScreen
            return RunOutcome.Opened(now.packageName, now.className)
        }
        return RunOutcome.NoNewScreen
    }

    private suspend fun focus(shell: ShellExecutor): List<FocusedWindow> =
        FocusedWindow.parse(shell.run(ShellCommand.read("dumpsys window | grep mCurrentFocus")).stdout)

    private fun openPhone(number: String) = open(dial(number).setPackage(phoneApp()).addFlags(PHONE_FLAGS))

    private fun open(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Оба номера должны попасть в одно приложение, поэтому оно указывается явно. */
    private fun phoneApp(): String? = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        ?.takeIf { dial("*#06#").setPackage(it).resolveActivity(context.packageManager) != null }

    private fun dial(number: String) = Intent(Intent.ACTION_DIAL, address(number))

    /** [Uri.fromParts] сам кодирует `#`: иначе всё после решётки потерялось бы. */
    private fun address(number: String) = Uri.fromParts("tel", number, null)

    private companion object {
        val NUMBER = Regex("[0-9*#]{2,40}")

        /** «Телефон» нужен здесь на мгновение, и в списке недавних приложений ему делать нечего. */
        const val PHONE_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        const val COVER_MS = 7_000L

        /** «Телефон» запоминает показанный номер в фоновой задаче. Поторопиться значит оставить код в поле. */
        const val SETTLE_MS = 500L
        const val CHECK_MS = 700L
        const val CHECKS = 6
    }
}

/** Окно, которое сейчас получает нажатия, своё на каждом экране телефона. Диалог в том же приложении отличается только [id]. */
internal data class FocusedWindow(val id: String, val packageName: String, val className: String) {
    companion object {
        private val LINE = Regex("""mCurrentFocus=Window\{(\S+) \S+ ([^\s/}]+)/([^\s}]+)""")

        fun parse(text: String): List<FocusedWindow> = LINE.findAll(text).map { match ->
            val (id, packageName, className) = match.destructured
            FocusedWindow(id, packageName, if (className.startsWith(".")) packageName + className else className)
        }.toList()
    }
}
