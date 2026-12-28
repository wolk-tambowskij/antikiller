package ru.antikiller.adb.platform

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import ru.antikiller.adb.connect.Availability
import ru.antikiller.adb.connect.ConnectionMethod
import ru.antikiller.adb.connect.MethodKind
import ru.antikiller.adb.process.copyTo
import ru.antikiller.adb.shell.ConnectFailure
import ru.antikiller.adb.shell.OutputSink
import ru.antikiller.adb.shell.ShellException
import ru.antikiller.adb.shell.ShellTransport
import ru.antikiller.adb.shell.cancellableBlocking
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/** Команды через уже установленный и запущенный Shizuku. */
class ShizukuMethod(private val context: Context) : ConnectionMethod {

    override val kind = MethodKind.SHIZUKU

    private val arguments = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellUserService::class.java.name))
        .daemon(false)
        .processNameSuffix("shell")
        .version(SERVICE_VERSION)

    override suspend fun availability(): Availability = when {
        !Shizuku.pingBinder() ->
            if (isInstalled()) Availability.NeedsAction(ConnectFailure.SHIZUKU_NOT_RUNNING)
            else Availability.Unsupported(ConnectFailure.SHIZUKU_NOT_INSTALLED)
        Shizuku.isPreV11() -> Availability.Unsupported(ConnectFailure.SHIZUKU_NOT_RUNNING)
        !isPermitted() -> Availability.NeedsAction(ConnectFailure.SHIZUKU_NO_PERMISSION)
        else -> Availability.Ready
    }

    override suspend fun connect(interactive: Boolean): ShellTransport {
        when (val state = availability()) {
            is Availability.Unsupported -> throw ShellException.ConnectFailed(state.reason)
            is Availability.NeedsAction ->
                if (state.reason != ConnectFailure.SHIZUKU_NO_PERMISSION || !interactive || !requestPermission()) {
                    throw ShellException.ConnectFailed(state.reason)
                }
            Availability.Ready -> Unit
        }
        val bound = CompletableDeferred<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                bound.complete(service)
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        try {
            Shizuku.bindUserService(arguments, connection)
            val binder = withTimeoutOrNull(BIND_TIMEOUT) { bound.await() }
                ?: throw ShellException.ConnectFailed(ConnectFailure.SHIZUKU_NOT_RUNNING, detail = "user service did not start")
            return ShizukuTransport(IShellService.Stub.asInterface(binder)) { unbind(connection) }
        } catch (e: Exception) {
            unbind(connection)
            throw e
        }
    }

    private fun unbind(connection: ServiceConnection) {
        runCatching { Shizuku.unbindUserService(arguments, connection, true) }
    }

    private fun isPermitted() = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    private fun isInstalled() = runCatching { context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }.isSuccess

    private suspend fun requestPermission(): Boolean {
        val code = requestCodes.getAndIncrement()
        val answer = CompletableDeferred<Boolean>()
        val listener = Shizuku.OnRequestPermissionResultListener { requestCode, result ->
            if (requestCode == code) answer.complete(result == PackageManager.PERMISSION_GRANTED)
        }
        Shizuku.addRequestPermissionResultListener(listener)
        try {
            Shizuku.requestPermission(code)
            return withTimeoutOrNull(PERMISSION_TIMEOUT) { answer.await() } ?: false
        } finally {
            Shizuku.removeRequestPermissionResultListener(listener)
        }
    }

    private companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

        /** Увеличивай при каждом изменении [ShellUserService], иначе Shizuku оставит старую копию. */
        const val SERVICE_VERSION = 1
        val BIND_TIMEOUT = 20.seconds
        val PERMISSION_TIMEOUT = 60.seconds
        val requestCodes = AtomicInteger(100)
    }
}

private class ShizukuTransport(
    private val service: IShellService,
    private val onClose: () -> Unit,
) : ShellTransport {

    @Volatile
    private var closed = false

    override val isOpen: Boolean get() = !closed && service.asBinder().isBinderAlive

    override suspend fun exec(command: String, sink: OutputSink): Int {
        val started = AtomicInteger(NOT_STARTED)
        return cancellableBlocking(
            Dispatchers.IO,
            onCancel = { started.get().takeIf { it != NOT_STARTED }?.let(service::kill) },
        ) {
            if (!isOpen) throw ShellException.ConnectionLost(null)
            try {
                val (outRead, outWrite) = ParcelFileDescriptor.createPipe()
                val (errRead, errWrite) = ParcelFileDescriptor.createPipe()
                val id = outWrite.use { out -> errWrite.use { err -> service.start(command, out, err) } }
                started.set(id)
                val errors = thread {
                    ParcelFileDescriptor.AutoCloseInputStream(errRead).use { it.copyTo(sink::stderr) }
                }
                ParcelFileDescriptor.AutoCloseInputStream(outRead).use { it.copyTo(sink::stdout) }
                errors.join()
                service.waitFor(id)
            } catch (e: RemoteException) {
                throw ShellException.ConnectionLost(e)
            } catch (e: IOException) {
                throw if (e is ShellException) e else ShellException.ConnectionLost(e)
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        onClose()
    }

    private companion object {
        const val NOT_STARTED = -1
    }
}
