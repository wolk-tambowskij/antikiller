package ru.antikiller.app.report

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.ApkFormatException
import ru.antikiller.analyzer.killers.ServiceOutline
import java.io.File
import java.io.IOException

/** Находит на телефоне код фирменного механизма и описывает, что он умеет. Файлы только читаются. */
class ServiceCode(private val context: Context) {

    /** Называет каждый прочитанный файл, даже если в нём ничего не нашлось: иначе непонятно, где искали. */
    suspend fun outline(service: String, packageName: String): List<String> {
        val lines = ArrayList<String>()
        val empty = ArrayList<String>()
        for (file in files(service, packageName)) {
            currentCoroutineContext().ensureActive()
            val name = "$file  ${file.length()}"
            try {
                ApkArchive(file).use { archive ->
                    val found = ServiceOutline(archive).read(service)
                    when {
                        found.isNotEmpty() -> lines += listOf(name) + found
                        // Android до 9 нередко хранит код отдельно, в оптимизированном виде: тогда описывать нечего.
                        archive.names("classes").isEmpty() -> empty += "$name  no code"
                        else -> empty += "$name  0"
                    }
                }
            } catch (e: IOException) {
                empty += "$name  ${e.javaClass.simpleName}"
            } catch (e: ApkFormatException) {
                empty += "$name  ${e.message}"
            }
        }
        return (if (lines.size > MAX_LINES) lines.take(MAX_LINES) + "… ${lines.size}" else lines) + empty
    }

    /**
     * Файлы с таким же именем, системный код, который загружает Android, и само приложение.
     * Приложение последним: в нём в основном экран, а длина описания ограничена.
     */
    private fun files(service: String, packageName: String): List<File> {
        val apk = try {
            File(context.packageManager.getApplicationInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES).publicSourceDir)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val named = FOLDERS.flatMap { File(it).listFiles().orEmpty().toList() }.filter { it.extension == "jar" && service in it.name.lowercase() }
        val loaded = CLASSPATHS.flatMap { System.getenv(it).orEmpty().split(':') }.filter { it.endsWith(".jar") }
        val vendor = System.getenv("BOOTCLASSPATH").orEmpty().split(':').filter { path -> VENDORS.any { it in path.substringAfterLast('/') } }
        return (named + (loaded + vendor).map(::File) + listOfNotNull(apk)).distinctBy { it.path }.filter { it.isFile }
    }

    private companion object {
        const val MAX_LINES = 3_000
        val FOLDERS = listOf("/system/framework", "/system_ext/framework", "/product/framework", "/vendor/framework")
        val CLASSPATHS = listOf("SYSTEMSERVERCLASSPATH", "STANDALONE_SYSTEMSERVER_JARS")
        val VENDORS = listOf("mediatek", "mtk")
    }
}
