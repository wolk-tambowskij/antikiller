package ru.antikiller.analyzer.codes

import ru.antikiller.analyzer.Localized

/**
 * Назначение кода, выведенное из программы, когда в словаре его нет. Пустое значит «не установлено»:
 * домыслов здесь нет.
 */
data class Purpose(
    /** Экран, который откроется, если у него есть своё название. */
    val title: Localized?,
    /** Экран, служба или событие, по одному разу. */
    val targets: List<CodeTarget>,
    val messages: List<Localized>,
) {
    val isUnknown get() = targets.isEmpty() && messages.isEmpty()

    companion object {
        fun of(code: FoundCode): Purpose {
            val targets = code.targets.distinctBy { listOf(it.kind, it.packageName, it.className ?: it.action) }
                .filter { it.className != null || it.packageName != null || it.action != null }
            return Purpose(targets.firstNotNullOfOrNull { it.title }, targets, code.messages.filter { it.en.isNotBlank() }.distinct())
        }
    }
}
