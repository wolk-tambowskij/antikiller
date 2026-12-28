package ru.antikiller.adb.kadb

import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCertException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import ru.antikiller.adb.journal.CommandJournal
import ru.antikiller.adb.journal.JournalEvent
import ru.antikiller.adb.key.StrictKeyStore
import java.net.ConnectException
import kotlin.time.Duration.Companion.seconds

enum class PairingFailure { BAD_CODE_FORMAT, PORT_CLOSED, WRONG_CODE_OR_EXPIRED, KEY_STORE, TIMED_OUT }

sealed interface PairingResult {
    data object Paired : PairingResult
    data class Failed(val failure: PairingFailure, val detail: String?) : PairingResult
}

/** Сопряжение по шестизначному коду из настроек «Отладка по Wi-Fi». */
class AdbPairing(
    private val keyStore: StrictKeyStore,
    private val journal: CommandJournal,
    private val deviceName: String,
    private val pair: suspend (port: Int, code: String, name: String) -> Unit = { port, code, name ->
        Kadb.pair(KadbTransport.LOCALHOST, port, code, name)
    },
) {
    suspend fun pair(port: Int, rawCode: String): PairingResult {
        val code = normalizeCode(rawCode)
            ?: return PairingResult.Failed(PairingFailure.BAD_CODE_FORMAT, detail = null)
        val failure = try {
            if (withTimeoutOrNull(TIMEOUT) { pair(port, code, deviceName) } != null) {
                keyStore.markPaired()
                journal.event(JournalEvent.PAIRED)
                return PairingResult.Paired
            }
            PairingResult.Failed(PairingFailure.TIMED_OUT, detail = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: KadbCertException) {
            PairingResult.Failed(PairingFailure.KEY_STORE, e.toString())
        } catch (e: ConnectException) {
            PairingResult.Failed(PairingFailure.PORT_CLOSED, e.toString())
        } catch (e: Exception) {
            // Неверный код Android показывает только обрывом обмена, отдельного ответа нет.
            PairingResult.Failed(PairingFailure.WRONG_CODE_OR_EXPIRED, e.toString())
        }
        journal.event(JournalEvent.PAIRING_FAILED, "${failure.failure}: ${failure.detail}")
        return failure
    }

    companion object {
        private val TIMEOUT = 20.seconds
        private const val CODE_LENGTH = 6

        /** Клавиатуры добавляют пробелы и дефисы, а цифры бывают не только ASCII. */
        fun normalizeCode(raw: String): String? {
            val digits = raw.filterNot { it.isWhitespace() || it == '-' || it == '\u200B' }
                .map { if (it.isDigit()) Character.getNumericValue(it).digitToChar() else return null }
            return digits.joinToString("").takeIf { it.length == CODE_LENGTH }
        }
    }
}
