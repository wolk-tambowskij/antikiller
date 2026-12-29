package ru.antikiller.app.lists

import kotlinx.serialization.Serializable

/** Какие отметки поставить и какие снять. */
@Serializable
data class ListEdits(val added: Set<String> = emptySet(), val removed: Set<String> = emptySet()) {
    val isEmpty get() = added.isEmpty() && removed.isEmpty()

    /** Последнее слово о приложении отменяет прежнее. */
    fun then(added: Set<String>, removed: Set<String>) = ListEdits(this.added - removed + added, this.removed - added + removed)

    operator fun minus(other: ListEdits) = ListEdits(added - other.added, removed - other.removed)

    /** Что из этого на телефоне пропало. */
    fun lostIn(content: ListContent, isInstalled: (String) -> Boolean) =
        ListEdits((added - content.packages - content.fixed).filterTo(LinkedHashSet(), isInstalled), removed intersect content.packages)
}

@Serializable
data class ListMemory(
    /** Разрешение работать в фоне, каким оно было до исключения: приложение → режим. */
    val background: Map<String, String> = emptyMap(),
    /** Что владелец изменил в списках, которые прошивка составляет заново. */
    val edits: Map<String, ListEdits> = emptyMap(),
) {
    fun edits(id: String) = edits[id] ?: ListEdits()

    fun withEdits(id: String, value: ListEdits) = copy(edits = if (value.isEmpty) edits - id else edits + (id to value))
}
