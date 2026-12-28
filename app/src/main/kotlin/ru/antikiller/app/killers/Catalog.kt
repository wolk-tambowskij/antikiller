package ru.antikiller.app.killers

import ru.antikiller.adb.system.Kill
import ru.antikiller.adb.system.KillKind
import ru.antikiller.adb.system.stoppedAfterScreenOff
import ru.antikiller.analyzer.killers.DisableLevel
import ru.antikiller.analyzer.killers.KillCode
import ru.antikiller.analyzer.killers.KillerBase
import ru.antikiller.analyzer.killers.KillerSignature

/** На чём основана находка. */
enum class Basis {
    KNOWN, CODE, LOG,

    /** Отключено здесь раньше. Журнал с тех пор мог опустеть, а включить обратно должно быть где. */
    OWNER,
}

/** Кого и сколько раз останавливал один инициатор. */
data class KillSummary(
    val count: Int,
    /** Пакет → сколько раз, сначала самые частые. */
    val victims: List<Pair<String, Int>>,
    val lastMillis: Long,
) {
    companion object {
        fun of(kills: List<Kill>): KillSummary? = if (kills.isEmpty()) null else KillSummary(
            kills.size,
            kills.groupingBy { it.victim }.eachCount().entries.sortedWith(compareBy({ -it.value }, { it.key })).map { it.key to it.value },
            kills.maxOf { it.timeMillis },
        )
    }
}

data class KillerEntry(
    val packageName: String,
    val signature: KillerSignature?,
    val basis: Set<Basis>,
    val code: KillCode?,
    val kills: KillSummary?,
    val killsSinceBoot: Int,
    val state: PackageState,
    /** Системная часть телефона или приложение, без которого им нельзя пользоваться. */
    val isProtected: Boolean,
) {
    /** Незнакомое приложение: нашлось по коду или по журналу, что будет без него, неизвестно. */
    val isSuspicion get() = signature == null
    val level get() = signature?.level ?: DisableLevel.CAREFUL
}

/** Что известно о телефоне без подключения. */
interface InstalledApps {
    fun state(packageName: String): PackageState

    /** Приложение, которому принадлежит процесс с таким именем. */
    fun ownerOf(process: String): String?

    /** Лаунчеры, настройки и другие места, откуда приложения закрывает сам владелец. */
    val closedByOwnerFrom: Set<String>
}

data class KillerReport(
    val entries: List<KillerEntry>,
    /** Остановки, за которыми не нашлось отдельного приложения: лимит, сама система, неизвестно кто. */
    val byLimit: KillSummary?,
    val bySystem: KillSummary?,
    val byUnknown: KillSummary?,
)

object KillerCatalog {
    fun build(
        base: KillerBase,
        apps: InstalledApps,
        isProtected: (String) -> Boolean,
        code: Map<String, KillCode>,
        history: KillHistory,
        bootMillis: Long,
        disabledHere: Set<String> = emptySet(),
    ): KillerReport {
        val names = base.killers.flatMap { signature -> signature.logNames.map { it to signature.packageName } }.toMap()
        val hidden = history.kills.stoppedAfterScreenOff(history.screenOffs).toSet()
        val insideSystem = base.killers.firstOrNull { it.switchOff != null && apps.state(it.packageName) != PackageState.MISSING }?.packageName

        val byPackage = HashMap<String, MutableList<Kill>>()
        val limit = ArrayList<Kill>()
        val system = ArrayList<Kill>()
        val unknown = ArrayList<Kill>()
        for (kill in history.kills) {
            val by = kill.by
            val owner = by?.let { names[it] ?: apps.ownerOf(it) }
            when {
                kill.kind == KillKind.PROCESS_LIMIT -> limit += kill
                kill in hidden && insideSystem != null -> byPackage.getOrPut(insideSystem) { ArrayList() } += kill
                by == Kill.SYSTEM -> system += kill
                // Приложение остановило само себя, или это сделал владелец.
                owner == kill.victim || owner in apps.closedByOwnerFrom -> Unit
                owner != null -> byPackage.getOrPut(owner) { ArrayList() } += kill
                else -> unknown += kill
            }
        }

        val packages = base.killers.map { it.packageName } + code.keys + byPackage.keys + disabledHere
        val entries = packages.distinct().mapNotNull { packageName ->
            val state = apps.state(packageName)
            if (state == PackageState.MISSING) return@mapNotNull null
            val signature = base.find(packageName)
            val kills = byPackage[packageName].orEmpty()
            KillerEntry(
                packageName, signature,
                basis = setOfNotNull(
                    Basis.KNOWN.takeIf { signature != null }, Basis.CODE.takeIf { packageName in code }, Basis.LOG.takeIf { kills.isNotEmpty() },
                    Basis.OWNER.takeIf { packageName in disabledHere },
                ),
                code[packageName], KillSummary.of(kills), kills.count { it.timeMillis >= bootMillis }, state, isProtected(packageName),
            )
        }
        val order = compareBy<KillerEntry>(
            { it.isSuspicion }, { it.level }, { it.state != PackageState.ENABLED }, { -(it.kills?.count ?: 0) }, { it.packageName },
        )
        return KillerReport(entries.sortedWith(order), KillSummary.of(limit), KillSummary.of(system), KillSummary.of(unknown))
    }
}
