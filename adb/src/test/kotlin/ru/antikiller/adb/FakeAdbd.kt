package ru.antikiller.adb

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Маленький adbd для тестов: настоящий протокол ADB по TCP (CNXN, AUTH, OPEN, WRTE, OKAY, CLSE) и
 * shell_v2, а ответы на команды задаёт тест. TLS и сопряжение он не умеет.
 */
class FakeAdbd(
    private val features: String = "shell_v2,cmd",
    private val auth: Auth = Auth.NONE,
    private val handler: Session.(command: String) -> Unit,
) : AutoCloseable {

    enum class Auth { NONE, ACCEPT_PUBLIC_KEY, NEVER_CONFIRM }

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val sockets = CopyOnWriteArrayList<Socket>()
    val port: Int get() = server.localPort
    val connections = AtomicInteger()
    val commands = ConcurrentLinkedQueue<String>()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                sockets += socket
                connections.incrementAndGet()
                thread(isDaemon = true) { runCatching { Connection(socket).serve() }; runCatching { socket.close() } }
            }
        }
    }

    /** Как выключение Wi-Fi: связь рвётся, порт остаётся открытым. */
    fun dropConnections() = sockets.forEach { runCatching { it.close() } }

    override fun close() {
        server.close()
        dropConnections()
    }

    /** Одна команда. Методы повторяют то, что делает процесс на телефоне. */
    inner class Session internal constructor(private val connection: Connection, private val local: Int, private val remote: Int) {
        internal val acks = LinkedBlockingQueue<Unit>()

        fun stdout(text: String) = stdout(text.toByteArray())
        fun stdout(bytes: ByteArray) = packet(1, bytes)
        fun stderr(text: String) = packet(2, text.toByteArray())
        fun exit(code: Int) = packet(3, byteArrayOf(code.toByte()))
        fun dropConnection() = connection.socket.close()
        fun hang() = Thread.sleep(60_000)

        private fun packet(id: Int, payload: ByteArray) {
            val framed = ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
                .put(id.toByte()).putInt(payload.size).put(payload).array()
            connection.send(WRTE, local, remote, framed)
            acks.take()
        }
    }

    inner class Connection(val socket: Socket) {
        private val input = DataInputStream(socket.getInputStream().buffered())
        private val sessions = java.util.concurrent.ConcurrentHashMap<Int, Session>()
        private val ids = AtomicInteger(1)

        @Synchronized
        fun send(command: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
            val message = ByteBuffer.allocate(24 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command).putInt(arg0).putInt(arg1).putInt(payload.size)
                .putInt(payload.sumOf { it.toInt() and 0xFF }).putInt(command.inv()).put(payload).array()
            socket.getOutputStream().apply { write(message); flush() }
        }

        private fun banner() = send(CNXN, 0x01000001, 1024 * 1024, "device::ro.product.name=fake;features=$features".toByteArray())

        fun serve() {
            while (true) {
                val header = ByteArray(24)
                try {
                    input.readFully(header)
                } catch (_: EOFException) {
                    return
                } catch (_: IOException) {
                    return
                }
                val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val command = fields.int
                val arg0 = fields.int
                val arg1 = fields.int
                val payload = ByteArray(fields.int).also { input.readFully(it) }
                when (command) {
                    CNXN -> if (auth == Auth.NONE) banner() else send(AUTH, 1, 0, ByteArray(20) { it.toByte() })
                    AUTH -> when {
                        arg0 == 2 -> send(AUTH, 1, 0, ByteArray(20) { it.toByte() })
                        arg0 == 3 && auth == Auth.ACCEPT_PUBLIC_KEY -> banner()
                    }
                    OPEN -> open(arg0, String(payload).trimEnd('\u0000'))
                    OKAY -> sessions[arg1]?.acks?.put(Unit)
                    CLSE -> sessions.remove(arg1)
                }
            }
        }

        private fun open(remote: Int, service: String) {
            val shell = service.substringAfter("shell,v2,raw:", missingDelimiterValue = "")
            if (shell.isEmpty()) return send(CLSE, 0, remote)
            commands += shell
            val local = ids.getAndIncrement()
            val session = Session(this, local, remote)
            sessions[local] = session
            send(OKAY, local, remote)
            thread(isDaemon = true) {
                runCatching {
                    session.handler(shell)
                    send(CLSE, local, remote)
                }
            }
        }
    }

    private companion object {
        fun code(name: String) = ByteBuffer.wrap(name.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).int
        val CNXN = code("CNXN")
        val AUTH = code("AUTH")
        val OPEN = code("OPEN")
        val OKAY = code("OKAY")
        val WRTE = code("WRTE")
        val CLSE = code("CLSE")
    }
}
