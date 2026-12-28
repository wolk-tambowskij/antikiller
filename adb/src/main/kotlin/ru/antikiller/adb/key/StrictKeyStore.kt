package ru.antikiller.adb.key

import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.KadbCertPolicy
import com.flyfishxu.kadb.cert.KadbPrivateKeyStore
import com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException

/**
 * Постоянное хранилище ключа ADB.
 *
 * Kadb заменяет ключ новым, если файл пуст или отсутствует, даже при
 * `autoHealInvalidPrivateKey = false`: телефон такой ключ не знает, и привязка пропадает молча.
 * Поэтому рядом хранится отметка «сопряжение было». Пока она стоит, пропавший или пустой ключ
 * это ошибка [KeyDamagedException], а новый ключ создаётся только после [forgetPairing].
 */
class StrictKeyStore(private val keyFile: File) {

    private val delegate = OkioFilePrivateKeyStore(keyFile.toOkioPath())
    private val marker = File(keyFile.path + ".paired")

    /** То, что видит Kadb. Наружу его тип не выходит: о Kadb знает только этот модуль. */
    private val guarded = object : KadbPrivateKeyStore {
        override fun readPrivateKeyPem(): ByteArray? {
            val pem = delegate.readPrivateKeyPem()
            if (isPaired && (pem == null || pem.isEmpty())) throw KeyDamagedException()
            return pem
        }

        override fun writePrivateKeyPemAtomic(privateKeyPem: ByteArray) {
            if (isPaired) throw KeyDamagedException()
            delegate.writePrivateKeyPemAtomic(privateKeyPem)
        }

        override fun clear() = delegate.clear()
    }

    /** Сопряжение с этим телефоном было, и его ключ должен лежать на месте. */
    val isPaired: Boolean get() = marker.exists()

    /** Подключает хранилище к Kadb. Вызывать до первого обращения к Kadb. */
    fun install() {
        KadbCert.configure(store = guarded, policy = KadbCertPolicy(autoHealInvalidPrivateKey = false))
    }

    fun markPaired() {
        keyFile.parentFile?.mkdirs()
        marker.writeText("1")
    }

    /** Отвязаться: следующий ключ будет новым, код придётся ввести заново. */
    fun forgetPairing() {
        marker.delete()
        delegate.clear()
        // Сбрасывает ключ, который Kadb держит в памяти.
        install()
    }
}

class KeyDamagedException : IOException("ADB key is missing or empty although the device was paired")
