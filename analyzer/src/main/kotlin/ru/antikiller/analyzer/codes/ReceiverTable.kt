package ru.antikiller.analyzer.codes

/**
 * Приёмники секретных кодов из `dumpsys package -f r receiver`. Для сверки: система видит и те
 * приложения, файлы которых не читаются. Без ключа `-f` она коды не печатает.
 */
class ReceiverTable {

    data class Receiver(val packageName: String, val className: String, val actions: List<String>, val hosts: List<String>)

    private class Filter(val packageName: String, val className: String) {
        val actions = LinkedHashSet<String>()
        val hosts = LinkedHashSet<String>()
    }

    /** Один приёмник печатается под каждой схемой и каждым action. */
    private val filters = LinkedHashMap<String, Filter>()
    private var current: Filter? = null

    fun add(line: String) {
        HEADER.matchEntire(line)?.let { match ->
            val (id, packageName, name, filter) = match.destructured
            current = filters.getOrPut("$id/$name/$filter") {
                Filter(packageName, if (name.startsWith(".")) packageName + name else name)
            }
            return
        }
        val filter = current ?: return
        val (kind, value) = VALUE.matchEntire(line)?.destructured ?: return
        when (kind) {
            "Action" -> filter.actions += value
            "Authority" -> filter.hosts += value
        }
    }

    fun secretCodeReceivers(): List<Receiver> = filters.values
        .filter { filter -> filter.actions.any { PackageAnalyzer.SECRET.containsMatchIn(it) } }
        .map { Receiver(it.packageName, it.className, it.actions.toList(), it.hosts.toList()) }

    private companion object {
        val HEADER = Regex("""\s+([0-9a-f]+) ([\w.]+)/([\w.$]+)(?: filter ([0-9a-f]+))?.*""")
        val VALUE = Regex("""\s+(Action|Authority): "([^"]*)".*""")
    }
}
