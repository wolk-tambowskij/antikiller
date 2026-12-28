package ru.antikiller.adb

import ru.antikiller.adb.connect.isListening
import ru.antikiller.adb.connect.isOwnService
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OwnServiceTest {
    private fun ip(text: String): InetAddress = InetAddress.getByName(text)

    @Test
    fun `only services of this phone are accepted`() {
        val own = listOf(ip("127.0.0.1"), ip("192.168.1.10"))
        assertTrue(isOwnService(listOf(ip("192.168.1.10")), own))
        assertFalse(isOwnService(listOf(ip("192.168.1.11")), own))
        assertFalse(isOwnService(emptyList(), own))
    }

    @Test
    fun `scope of a link-local address does not matter`() {
        val bytes = ip("fe80::1").address
        assertTrue(isOwnService(listOf(Inet6Address.getByAddress(null, bytes, 3)), listOf(Inet6Address.getByAddress(null, bytes, -1))))
    }

    @Test
    fun `listening port is recognised without connecting to it`() {
        val port = ServerSocket(0).use { assertTrue(isListening(it.localPort)); it.localPort }
        assertFalse(isListening(port))
    }
}
