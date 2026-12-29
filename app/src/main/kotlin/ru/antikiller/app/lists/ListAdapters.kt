package ru.antikiller.app.lists

import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.shell.shellQuote
import ru.antikiller.adb.system.SettingKey
import ru.antikiller.adb.system.changeState
import ru.antikiller.adb.system.getRawSetting
import ru.antikiller.adb.system.getSetting
import ru.antikiller.adb.system.putSetting
import ru.antikiller.app.killers.KeyedDump

/** Что сейчас в списке. */
data class ListContent(
    /** Отмеченные приложения. */
    val packages: Set<String>,
    /** Отметки, которые поставила прошивка: снять их нельзя. */
    val fixed: Set<String> = emptySet(),
    /** Записи о процессах: остаются как есть. */
    val processes: List<String> = emptyList(),
    /** Записи, которые ничего не значат. */
    val broken: List<String> = emptyList(),
    /** Своего списка нет, действует вшитый в механизм. */
    val isBuiltIn: Boolean = false,
    /** Список записан с ошибкой, и механизм его не читает: действует вшитый. */
    val isUnreadable: Boolean = false,
    /** Настройка существует, её можно удалить и вернуть вшитый список. */
    val isStored: Boolean = false,
)

/** Чтение списка одного формата. */
interface ListAdapter {
    /** `null`: телефон такого списка не показал. */
    suspend fun read(): ListContent?
}

/** Список, формат записи которого известен. */
interface EditableList : ListAdapter {
    /**
     * Меняет только названное: остальное могло измениться с тех пор, как список показали.
     * @return что прочитано после записи
     */
    suspend fun change(added: Set<String>, removed: Set<String>): ListContent?
}

/** Исключения из оптимизации батареи: есть на любом телефоне. */
class BatteryList(private val shell: ShellExecutor) : EditableList {

    override suspend fun read(): ListContent? = parse(shell.run(ShellCommand.read(READ)).stdout)

    override suspend fun change(added: Set<String>, removed: Set<String>): ListContent? {
        val changes = added.map { "+" + PackageName.of(it) } + removed.map { "-" + PackageName.of(it) }
        for (part in changes.chunked(PER_COMMAND)) shell.changeState("$READ ${part.joinToString(" ")}")
        return read()
    }

    companion object {
        private const val READ = "dumpsys deviceidle whitelist"
        private const val PER_COMMAND = 40

        /** Строки вида `user,имя,uid`. */
        fun parse(output: String): ListContent? {
            val lines = output.lineSequence().map { it.trim().split(',') }.filter { it.size >= 2 && PackageName.parse(it[1]) != null }.toList()
            // На каждом телефоне в этом списке есть части самой системы: пустой ответ значит, что его не показали.
            if (lines.isEmpty()) return null
            val byKind = lines.groupBy({ it[0] }, { it[1] })
            val fixed = (byKind["system"].orEmpty() + byKind["system-excidle"].orEmpty()).toSet()
            return ListContent(packages = byKind["user"].orEmpty().toSet() - fixed, fixed = fixed)
        }
    }
}

/** Настройка вида `имя;тип#имя;тип`. */
class NameTypeSetting(private val shell: ShellExecutor, private val user: Int, private val spec: NameTypeSpec) : EditableList {
    private val key = SettingKey(spec.setting.table.command, spec.setting.key)

    override suspend fun read(): ListContent {
        val value = shell.getSetting(user, key)
        val list = NameTypeList.parse(value.orEmpty())
        // Без единого приложения настройка ничего не заменяет.
        val isBuiltIn = list.packages.isEmpty()
        return ListContent(
            packages = (if (isBuiltIn) builtIn() else list.packages).toSet(),
            processes = list.processes,
            broken = list.broken,
            isBuiltIn = isBuiltIn,
            isUnreadable = !list.isReadable,
            isStored = value != null,
        )
    }

    override suspend fun change(added: Set<String>, removed: Set<String>): ListContent {
        val current = NameTypeList.parse(shell.getSetting(user, key).orEmpty())
        // Заданный список заменяет вшитый целиком, поэтому начинать нужно с вшитого.
        val start = if (current.packages.isEmpty()) current.with(builtIn(), emptySet()) else current
        val changed = start.with(added, removed)
        shell.putSetting(user, key, changed.toString().ifEmpty { null })
        return read()
    }

    /** Удаляет настройку: снова действует вшитый список. */
    suspend fun reset(): ListContent {
        shell.putSetting(user, key, null)
        return read()
    }

    private suspend fun builtIn(): List<String> =
        spec.builtIn + spec.builtInFrom?.let { XmlList.items(shell, it.file, it.tag) }.orEmpty().filter { PackageName.parse(it) != null }
}

/** Имена через запятую. Чужую настройку с нуля не создаём: без неё неизвестно, читает ли её прошивка. */
class NamesSetting(private val shell: ShellExecutor, private val user: Int, spec: NamesSpec) : EditableList {
    private val key = SettingKey(spec.setting.table.command, spec.setting.key)

    override suspend fun read(): ListContent? {
        val (packages, others) = (items() ?: return null).partition { PackageName.parse(it) != null }
        return ListContent(packages.toSet(), processes = others, isStored = true)
    }

    override suspend fun change(added: Set<String>, removed: Set<String>): ListContent? {
        val current = items() ?: return null
        shell.putSetting(user, key, (current - removed + added.map { PackageName.of(it).value }).distinct().joinToString(","))
        return read()
    }

    private suspend fun items(): List<String>? = shell.getRawSetting(user, key)?.split(',', ' ')?.filter { it.isNotEmpty() }
}

/** Значение в выводе команды: только просмотр. */
class DumpList(private val shell: ShellExecutor, private val spec: DumpSpec) : ListAdapter {
    override suspend fun read(): ListContent? {
        val dump = KeyedDump.parse(shell.run(ShellCommand.read(spec.read)).stdout)
        return if (spec.key in dump) ListContent(packages = dump.packages(spec.key).toSet()) else null
    }
}

/** Файл прошивки: только просмотр. */
class XmlList(private val shell: ShellExecutor, private val spec: XmlSpec) : ListAdapter {
    override suspend fun read(): ListContent? {
        val text = text(shell, spec.file) ?: return null
        return ListContent(packages = parse(text, spec.packages).toSet(), processes = parse(text, spec.processes))
    }

    companion object {
        suspend fun items(shell: ShellExecutor, file: String, tag: String): List<String> = text(shell, file)?.let { parse(it, tag) }.orEmpty()

        private suspend fun text(shell: ShellExecutor, file: String): String? =
            shell.run(ShellCommand.read("cat ${shellQuote(file)} 2>/dev/null")).stdout.ifBlank { null }

        /** Простые элементы `<имя>значение</имя>`. */
        fun parse(xml: String, tag: String): List<String> {
            val withoutComments = xml.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
            return Regex("""<${Regex.escape(tag)}(?:\s[^>]*)?>([^<]*)</""").findAll(withoutComments)
                .map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.distinct().toList()
        }
    }
}
