package ru.antikiller.app.codes

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.codes.CodeEntry
import java.util.concurrent.atomic.AtomicBoolean

enum class HandoverWay { DIALER, CLIPBOARD }

/**
 * Согласие владельца на одну передачу одного кода. Создаётся только кнопкой подтверждения в
 * предупреждающем окне. Действует один раз и только для того, что было показано в этом окне:
 * если после нового поиска риск изменился, понадобится новое согласие.
 */
class RiskConsent private constructor(private val entry: CodeEntry, private val way: HandoverWay) {
    private val isUsed = AtomicBoolean()

    internal fun use(entry: CodeEntry, way: HandoverWay): Boolean =
        this.entry == entry && this.way == way && isUsed.compareAndSet(false, true)

    companion object {
        fun givenByOwner(entry: CodeEntry, way: HandoverWay) = RiskConsent(entry, way)
    }
}

enum class HandoverResult {
    DONE,

    /** Код рискованный, а согласия нет, оно уже использовано или дано на другой код. */
    CONSENT_NEEDED,

    /** Неизвестно, как набирать этот код. */
    NO_FORMAT,

    /** Звонилки нет, или она не приняла код. */
    NO_DIALER,
}

/**
 * Единственный путь, которым код покидает приложение. Запрет на рискованные коды стоит здесь, а не
 * в интерфейсе. Сам AntiKiller ничего не набирает: код лишь появляется в поле номера, исполняет его
 * звонилка по нажатию кнопки вызова.
 */
class CodeHandover(private val platform: Platform) {

    interface Platform {
        /** @return false, если открыть звонилку не удалось */
        fun openDialer(number: String): Boolean
        fun copy(text: String)
    }

    fun send(entry: CodeEntry, way: HandoverWay, consent: RiskConsent? = null): HandoverResult {
        val dial = entry.dial ?: return HandoverResult.NO_FORMAT
        if (needsConsent(entry) && consent?.use(entry, way) != true) return HandoverResult.CONSENT_NEEDED
        when (way) {
            HandoverWay.DIALER -> if (!platform.openDialer(dial.text)) return HandoverResult.NO_DIALER
            HandoverWay.CLIPBOARD -> platform.copy(dial.text)
        }
        return HandoverResult.DONE
    }

    companion object {
        fun needsConsent(entry: CodeEntry) = entry.risk != Risk.VIEW
    }
}

class AndroidHandover(private val context: Context) : CodeHandover.Platform {

    val hasDialer: Boolean get() = intent("*#06#").resolveActivity(context.packageManager) != null

    override fun openDialer(number: String): Boolean = try {
        context.startActivity(intent(number).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    override fun copy(text: String) =
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))

    /** [Uri.fromParts] сам кодирует `#`: иначе всё после решётки потерялось бы. */
    private fun intent(number: String) = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
}
