package ru.antikiller.analyzer.codes

import ru.antikiller.analyzer.Risk

/** Строка списка кодов: что нашли, как это набрать и чем это грозит. */
data class CodeEntry(
    val found: FoundCode,
    /** null: способ набора не установлен, выполнить код нельзя. */
    val dial: DialString?,
    /** Запись словаря или null, если описание придётся строить по коду программы. */
    val known: CodeDictionary.Entry?,
    val risk: Risk,
    /** Стандартный код, которого в этом «Телефоне» найти не удалось. */
    val mayBeUnsupported: Boolean = false,
) {
    val id get() = "${found.packageName}/${found.code}"
}

object CodeCatalog {

    const val IMEI = "*#06#"
    const val REGULATORY = "*#07#"
    val STANDARD = setOf(IMEI, REGULATORY)

    /**
     * Сводит разбор всех приложений в один список.
     *
     * @param hasTelephony есть ли у устройства сотовая связь: без неё стандартные коды не нужны
     */
    fun build(
        reports: List<PackageReport>,
        dictionary: CodeDictionary,
        formats: DialFormats,
        hasTelephony: Boolean,
    ): List<CodeEntry> {
        val found = reports.flatMap { it.codes }
        val standard = if (hasTelephony) STANDARD else emptySet()
        val inDialer = found.filter { it.source == CodeSource.DIALER && it.state != CodeState.OTHER_VARIANT }.map { it.code }.toSet()
        val standardEntries = standard.map { code ->
            val known = dictionary.find(CodeDictionary.ANY_PACKAGE, code)
            val item = FoundCode(CodeDictionary.ANY_PACKAGE, 0, code, CodeSource.STANDARD, autoRisk = Risk.VIEW)
            CodeEntry(item, formats.dial(item), known, Risk.VIEW, mayBeUnsupported = code == REGULATORY && code !in inDialer)
        }
        val others = found
            .filter { it.source != CodeSource.DIALER || it.code !in standard }
            // Один литерал часто есть и в «Телефоне», и в службе телефонии: оставляем тот, что точно действует.
            .sortedBy { it.state }
            .distinctBy { if (it.source == CodeSource.DIALER) it.code else "${it.packageName}/${it.code}" }
            .map { code ->
                val known = dictionary.find(code.packageName, code.code)
                CodeEntry(code, formats.dial(code), known, risk(known, code))
            }
        return standardEntries + others
    }

    /** Словарю верим только для проверенной версии приложения; в других берём более строгую из двух оценок. */
    fun risk(known: CodeDictionary.Entry?, found: FoundCode): Risk = when {
        known == null -> found.autoRisk
        known.versionCode == found.versionCode -> known.risk
        else -> maxOf(known.risk, found.autoRisk)
    }
}
