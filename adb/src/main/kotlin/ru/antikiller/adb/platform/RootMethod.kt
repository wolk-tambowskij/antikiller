package ru.antikiller.adb.platform

import ru.antikiller.adb.connect.Availability
import ru.antikiller.adb.connect.ConnectionMethod
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.process.ProcessTransport
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellTransport
import java.io.File

/** Уже имеющийся root. Приложение его не добывает, только ищет готовый `su`. */
class RootMethod : ConnectionMethod {

    override val kind = MethodKind.ROOT

    override suspend fun availability(): Availability =
        if (findSu() != null) Availability.Ready else Availability.Unsupported(ConnectFailure.ROOT_NOT_FOUND)

    override suspend fun connect(interactive: Boolean): ShellTransport {
        val su = findSu() ?: throw ShellException.ConnectFailed(ConnectFailure.ROOT_NOT_FOUND)
        return ProcessTransport(listOf(su, "-c"))
    }

    private fun findSu(): String? {
        val path = System.getenv("PATH").orEmpty().split(':').filter { it.isNotEmpty() }
        return (path + KNOWN_DIRS).distinct().map { "$it/su" }.firstOrNull { File(it).exists() }
    }

    private companion object {
        val KNOWN_DIRS = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/debug_ramdisk", "/product/bin", "/data/adb/ksu/bin")
    }
}
