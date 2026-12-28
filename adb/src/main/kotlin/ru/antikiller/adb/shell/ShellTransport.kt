package ru.antikiller.adb.shell

/** Приёмник вывода команды. Куски приходят как есть и могут разрезать букву посередине. */
interface OutputSink {
    fun stdout(bytes: ByteArray, offset: Int, length: Int)
    fun stderr(bytes: ByteArray, offset: Int, length: Int)
}

/** Уже открытое подключение к shell одним из способов. */
interface ShellTransport : AutoCloseable {
    val isOpen: Boolean

    /**
     * Выполняет команду, возвращает код возврата.
     * Обрыв связи: [ShellException.ConnectionLost]. Отмена корутины прерывает команду.
     */
    suspend fun exec(command: String, sink: OutputSink): Int

    override fun close()
}
