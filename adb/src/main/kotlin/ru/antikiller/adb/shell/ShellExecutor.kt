package ru.antikiller.adb.shell

/**
 * Единственный способ выполнить команду. Остальное приложение не знает, чем именно
 * подключено: отладкой по Wi-Fi, ADB по TCP, Shizuku или root.
 */
interface ShellExecutor {
    /** Выполняет команду и собирает вывод. Команды идут по очереди. */
    @Throws(ShellException::class)
    suspend fun run(command: ShellCommand): ShellResult

    /**
     * Выполняет команду и отдаёт stdout построчно, не накапливая его. Для `dumpsys package` и
     * `dumpsys activity exit-info`, которые выдают мегабайты. В результате [ShellResult.stdout] пуст.
     */
    @Throws(ShellException::class)
    suspend fun stream(command: ShellCommand, onLine: (String) -> Unit): ShellResult
}
