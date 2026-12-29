package ru.antikiller.app.lists

/** Строка на экране выбора. */
data class ListRow(
    val packageName: String,
    val name: String,
    val isChecked: Boolean,
    /** Отметка поставлена прошивкой. */
    val isFixed: Boolean = false,
    val isInstalled: Boolean = true,
)

enum class AppGroup { OWN, SYSTEM }

/** Что показать на экране выбора. */
data class ListPage(
    /** Уже в списке. Стоят первыми, а только что отмеченное остаётся на месте, чтобы не убегать из-под пальца. */
    val saved: List<ListRow>,
    /** Есть в списке, но нет на телефоне. Отметки прошивки сюда не входят: сделать с ними всё равно ничего нельзя. */
    val missing: List<ListRow>,
    val others: List<ListRow>,
    /** Сколько приложений нашлось в каждой группе. */
    val counts: Map<AppGroup, Int>,
) {
    val isEmpty get() = saved.isEmpty() && missing.isEmpty() && others.isEmpty()

    companion object {
        /**
         * @param group `null`: все приложения вместе и только те, что уже в списке: он открыт для просмотра
         * @param changes ещё не сохранённые отметки
         */
        fun build(content: ListContent, apps: AppList, group: AppGroup?, query: String, changes: Map<String, Boolean>): ListPage {
            val text = query.trim()
            fun matches(vararg values: String) = text.isEmpty() || values.any { it.contains(text, ignoreCase = true) }
            fun row(app: AppItem) = ListRow(
                app.packageName, app.name,
                isChecked = app.packageName in content.fixed || changes[app.packageName] ?: (app.packageName in content.packages),
                isFixed = app.packageName in content.fixed,
            )
            val inList = content.packages + content.fixed
            val found = apps.items.values.filter { (it.hasCode || it.packageName in inList) && matches(it.name, it.packageName) }
            val visible = found.filter { app ->
                when (group) {
                    null -> app.packageName in inList
                    AppGroup.OWN -> !app.isSystem
                    AppGroup.SYSTEM -> app.isSystem
                }
            }.sortedWith(compareBy({ it.name.lowercase() }, { it.packageName }))
            val (saved, others) = visible.partition { it.packageName in inList }
            return ListPage(
                saved = saved.map(::row).sortedBy { it.isFixed },
                // Пока прочитаны не все приложения, судить рано.
                missing = if (!apps.isComplete) emptyList() else (content.packages - apps.items.keys).filter { matches(it) }.sorted().map { name ->
                    ListRow(name, name, isChecked = changes[name] ?: true, isInstalled = false)
                },
                others = others.map(::row),
                counts = AppGroup.entries.associateWith { wanted -> found.count { it.isSystem == (wanted == AppGroup.SYSTEM) } },
            )
        }

        /** Отметка, которая вернулась к сохранённой, больше не изменение. */
        fun toggled(content: ListContent, changes: Map<String, Boolean>, packageName: String): Map<String, Boolean> {
            if (packageName in content.fixed) return changes
            val isSaved = packageName in content.packages
            val isChecked = changes[packageName] ?: isSaved
            return if (!isChecked == isSaved) changes - packageName else changes + (packageName to !isChecked)
        }
    }
}
