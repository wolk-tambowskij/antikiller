package ru.antikiller.app.lists

import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellCommand
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.changeState
import ru.antikiller.app.killers.KeyedDump

/**
 * Список, который служба держит в памяти, например исключения DuraSpeed.
 *
 * @param call начало команды, которая вызывает метод службы со списком имён; `null`: вызвать его нечем
 * @param mine что уже добавлено здесь: среди системных приложений это не отметка прошивки
 */
class ServiceList(
    private val shell: ShellExecutor,
    private val spec: DumpSpec,
    private val write: ServiceWrite,
    private val call: String?,
    private val mine: Set<String>,
) : EditableList {

    override suspend fun read(): ListContent? = read(mine)

    override suspend fun change(added: Set<String>, removed: Set<String>): ListContent? {
        val new = added.map { PackageName.of(it).value }
        val current = dump() ?: return null
        // Метод заменяет список целиком, поэтому передаётся и то, что в нём уже было.
        if (call != null) shell.changeState((listOf(call) + (current.names(spec.key) - removed + new).distinct()).joinToString(" "))
        val after = read(mine + added) ?: return null
        val left = new - after.packages
        if (left.isEmpty()) return after
        shell.changeState("${write.add} ${left.joinToString(" ")}")
        return read(mine + added)
    }

    private suspend fun read(mine: Set<String>): ListContent? {
        val dump = dump() ?: return null
        val system = dump.names(write.system).toSet()
        val fixed = system - mine
        return ListContent(packages = dump.names(spec.key).toSet() - fixed + (system intersect mine), fixed = fixed)
    }

    private suspend fun dump(): KeyedDump? = KeyedDump.parse(shell.run(ShellCommand.read(spec.read)).stdout).takeIf { spec.key in it }
}
