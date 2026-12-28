package ru.antikiller.app.codes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.codes.CodeEntry
import java.util.concurrent.atomic.AtomicBoolean

enum class HandoverWay {
    /** Код выполняется сразу: экран открывает сам AntiKiller, остальное делает приложение «Телефон». */
    RUN,
    CLIPBOARD,
}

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

    /** Приложения «Телефон» нет, или оно не приняло код. */
    NO_PHONE_APP,
}

/**
 * Единственный путь, которым код покидает приложение. Запрет на рискованные коды стоит здесь, а не
 * в интерфейсе.
 */
class CodeHandover(private val platform: Platform) {

    interface Platform {
        /** @return false, если выполнить код некому */
        fun run(entry: CodeEntry): Boolean
        fun copy(text: String)
    }

    fun send(entry: CodeEntry, way: HandoverWay, consent: RiskConsent? = null): HandoverResult {
        val dial = entry.dial
        // Чтобы открыть экран, знать способ набора не нужно.
        if (dial == null && (way == HandoverWay.CLIPBOARD || entry.found.opens == null)) return HandoverResult.NO_FORMAT
        if (needsConsent(entry) && consent?.use(entry, way) != true) return HandoverResult.CONSENT_NEEDED
        when (way) {
            HandoverWay.RUN ->
                if (!platform.run(entry)) return if (dial == null) HandoverResult.NO_FORMAT else HandoverResult.NO_PHONE_APP
            HandoverWay.CLIPBOARD -> platform.copy(dial!!.text)
        }
        return HandoverResult.DONE
    }

    companion object {
        fun needsConsent(entry: CodeEntry) = entry.risk != Risk.VIEW
    }
}

class AndroidHandover(private val context: Context, private val runner: CodeRunner) : CodeHandover.Platform {

    override fun run(entry: CodeEntry): Boolean = runner.start(entry)

    override fun copy(text: String) =
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
}
