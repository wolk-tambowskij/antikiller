package ru.antikiller.app.codes

import android.content.Context
import android.content.pm.PackageManager
import ru.antikiller.analyzer.codes.CodeCatalog
import ru.antikiller.analyzer.codes.CodeDictionary
import ru.antikiller.analyzer.codes.CodeEntry
import ru.antikiller.analyzer.codes.DialFormats
import ru.antikiller.analyzer.codes.PackageReport

/** Описания кодов и способы набора из assets. */
class CodeBook(context: Context) {
    private val dictionary by lazy { CodeDictionary.parse(read(context, "codes/dictionary.json")) }
    private val formats by lazy { DialFormats.parse(read(context, "codes/formats.json")) }
    private val hasTelephony = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    fun entries(reports: List<PackageReport>): List<CodeEntry> = CodeCatalog.build(reports, dictionary, formats, hasTelephony)

    private fun read(context: Context, path: String) = context.assets.open(path).bufferedReader().use { it.readText() }
}
