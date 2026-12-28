package ru.antikiller.analyzer.apk

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Приложение на диске: базовый APK и, если есть, его части. Только чтение. */
class ApkArchive(base: File, splits: List<File> = emptyList()) : Closeable {

    private val zips = buildList {
        try {
            (listOf(base) + splits).forEach { add(ZipFile(it)) }
        } catch (e: IOException) {
            forEach { it.close() }
            throw e
        }
    }

    fun read(path: String): ByteArray? {
        for (zip in zips) {
            val entry = zip.getEntry(path) ?: continue
            return zip.getInputStream(entry).use { it.readBytes() }
        }
        return null
    }

    /** Размер распакованного файла или -1, если файла нет. */
    fun size(path: String): Long = zips.firstNotNullOfOrNull { it.getEntry(path)?.size } ?: -1

    fun names(prefix: String): List<String> =
        zips.flatMap { zip -> zip.entries().asSequence().map { it.name }.filter { it.startsWith(prefix) }.toList() }

    internal fun dexFiles(): List<DexLocation> = zips.flatMapIndexed { index, zip ->
        zip.entries().asSequence()
            .filter { DEX_NAME.matches(it.name) }
            .map { DexLocation(index, it.name, it.size) }
            .sortedBy { it.name.length * 1000 + it.name.hashCode() % 1000 }
            .toList()
    }

    internal fun read(location: DexLocation): ByteArray {
        val zip = zips[location.zip]
        return zip.getInputStream(zip.getEntry(location.name)).use { it.readBytes() }
    }

    override fun close() = zips.forEach { it.close() }

    private companion object {
        val DEX_NAME = Regex("""classes\d*\.dex""")
    }
}

internal data class DexLocation(val zip: Int, val name: String, val size: Long)
