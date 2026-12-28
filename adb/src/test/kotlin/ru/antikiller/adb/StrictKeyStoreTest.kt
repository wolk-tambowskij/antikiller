package ru.antikiller.adb

import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.KadbCertException
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import ru.antikiller.adb.kadb.KadbTransport
import ru.antikiller.adb.key.StrictKeyStore
import ru.antikiller.adb.shell.ConnectFailure
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StrictKeyStoreTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val file by lazy { File(temp.root, "adb/adb_key") }

    private fun key() = KadbCert.ensureReady().privateKeyPem

    @Test
    fun `key survives a restart`() {
        StrictKeyStore(file).install()
        val first = key()
        StrictKeyStore(file).markPaired()
        StrictKeyStore(file).install()
        assertContentEquals(first, key())
    }

    @Test
    fun `lost key of a paired phone is an error, not a new key`() {
        StrictKeyStore(file).apply { install(); key(); markPaired() }
        file.delete()
        StrictKeyStore(file).install()
        val error = assertFailsWith<KadbCertException> { key() }
        assertEquals(ConnectFailure.KEY_DAMAGED, KadbTransport.classify(error))
        assertFalse(file.exists())
    }

    @Test
    fun `empty key of a paired phone is an error, not a new key`() {
        StrictKeyStore(file).apply { install(); key(); markPaired() }
        file.writeBytes(ByteArray(0))
        StrictKeyStore(file).install()
        assertFailsWith<KadbCertException> { key() }
        assertEquals(0, file.length())
    }

    @Test
    fun `damaged key is an error, not a new key`() {
        StrictKeyStore(file).apply { install(); key(); markPaired() }
        file.writeText("-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n")
        StrictKeyStore(file).install()
        val error = assertFailsWith<KadbCertException> { key() }
        assertEquals(ConnectFailure.KEY_DAMAGED, KadbTransport.classify(error))
    }

    @Test
    fun `new key appears only after forgetting the pairing`() {
        val store = StrictKeyStore(file).apply { install() }
        val first = key()
        store.markPaired()
        store.forgetPairing()
        assertFalse(store.isPaired)
        assertFalse(first.contentEquals(key()))
        assertTrue(file.length() > 0)
    }
}
