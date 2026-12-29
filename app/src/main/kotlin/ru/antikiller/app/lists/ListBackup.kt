package ru.antikiller.app.lists

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.antikiller.adb.shell.PackageName

/** Отметки владельца из одного списка. */
@Serializable
data class SavedList(
    val id: String,
    /** Название на языке приложения: файл можно прочитать и глазами. */
    val title: String,
    val packages: List<String>,
)

/** Файл с отметками из всех списков. Хранит его владелец. */
@Serializable
data class ListBackup(
    /** Версия записи. По этому полю узнаётся и сам файл. */
    @SerialName("antikillerLists") val format: Int,
    val phone: String,
    val created: String,
    val lists: List<SavedList>,
) {
    override fun toString(): String = JSON.encodeToString(this)

    companion object {
        private const val FORMAT = 1
        private val JSON = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
        }

        /** Вшитый список и отметки прошивки в файл не идут: владелец их не ставил. */
        fun of(lists: List<PhoneList>, phone: String, created: String, title: (PhoneList) -> String) = ListBackup(
            FORMAT, phone, created,
            lists.filter { it.spec?.isEditable != false && it.content?.isBuiltIn != true && (it.content != null || !it.lost.isEmpty) }.map { list ->
                // Сброшенное прошивкой владелец всё ещё считает отмеченным, даже пока механизм выключен.
                SavedList(list.id, title(list), (list.content?.packages.orEmpty() + list.lost.added - list.lost.removed).sorted())
            },
        )

        /** `null`: это не такой файл или его записала более новая версия. Имена приложений проверяются здесь же. */
        fun parse(text: String): ListBackup? = try {
            JSON.decodeFromString<ListBackup>(text.removePrefix("\uFEFF")).takeIf { it.format == FORMAT }?.let { backup ->
                backup.copy(lists = backup.lists.distinctBy { it.id }.map { list -> list.copy(packages = list.packages.filter { PackageName.parse(it) != null }.distinct()) })
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Что восстановление изменит в одном списке. */
data class ListPlan(
    val id: String,
    val add: Set<String>,
    /** Отмечено на телефоне, а в файле нет. */
    val extra: Set<String>,
    /** Есть в файле, но не на телефоне. */
    val missing: Set<String>,
) {
    /** @param isExact убрать отметки, которых нет в файле */
    fun edits(isExact: Boolean) = ListEdits(add, if (isExact) extra else emptySet())
}

data class RestorePlan(
    val lists: List<ListPlan>,
    /** Списки, которых на этом телефоне нет или которые сейчас нельзя изменить. */
    val absent: List<SavedList>,
) {
    fun edits(isExact: Boolean): Map<String, ListEdits> = lists.associate { it.id to it.edits(isExact) }.filterValues { !it.isEmpty }

    companion object {
        fun of(backup: ListBackup, lists: List<PhoneList>, isInstalled: (String) -> Boolean): RestorePlan {
            val editable = lists.filter { it.isEditable }.associateBy { it.id }
            val (known, absent) = backup.lists.partition { it.id in editable }
            return RestorePlan(
                known.map { saved ->
                    val content = editable.getValue(saved.id).content!!
                    val (here, missing) = saved.packages.partition(isInstalled)
                    ListPlan(saved.id, add = here.toSet() - content.packages - content.fixed, extra = content.packages - saved.packages.toSet(), missing = missing.toSet())
                },
                absent,
            )
        }
    }
}
