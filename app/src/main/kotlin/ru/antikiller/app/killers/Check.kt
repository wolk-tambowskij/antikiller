package ru.antikiller.app.killers

import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.RunningServices

/** Что стало с отключённым приложением. Процесс и служба это разные факты, поэтому они показаны отдельно. */
data class PackageCheck(
    val packageName: String,
    val state: PackageState,
    /** Номера его процессов. */
    val pids: List<Int>,
    val services: List<String>,
    /** Сколько приложений он остановил с момента загрузки. */
    val killsSinceBoot: Int,
    /** Работает ли механизм, который живёт отдельно от приложения; `null`: такого у него нет. */
    val switch: SwitchState?,
    /** Телефон ещё не перезагружали: процесс может доживать с прошлого раза. */
    val isBeforeReboot: Boolean,
) {
    val isOff get() = state != PackageState.ENABLED

    val verdict: CheckVerdict
        get() = when {
            !isOff -> CheckVerdict.CAME_BACK
            switch == SwitchState.ON -> CheckVerdict.SWITCH_IS_ON
            isBeforeReboot -> CheckVerdict.REBOOT_NEEDED
            killsSinceBoot > 0 || services.isNotEmpty() -> CheckVerdict.STILL_WORKS
            pids.isNotEmpty() -> CheckVerdict.IDLE_PROCESS
            switch == SwitchState.UNKNOWN -> CheckVerdict.SWITCH_UNKNOWN
            else -> CheckVerdict.OFF
        }
}

enum class CheckVerdict {
    /** Не запущен и никого не останавливает. */
    OFF,

    /** Процесс есть, но служба не работает и остановок нет. */
    IDLE_PROCESS,

    /** Служба работает или остановки продолжаются. */
    STILL_WORKS,

    /** Приложение отключено, а его механизм работает. */
    SWITCH_IS_ON,

    /** Приложение отключено и не запущено, а работает ли его механизм, телефон не говорит. */
    SWITCH_UNKNOWN,

    /** Приложение снова включено: прошивка или обновление вернули его. */
    CAME_BACK,

    REBOOT_NEEDED,
}

class Checker(private val shell: ShellExecutor, private val packages: PackageControl, private val switches: SwitchControl) {

    /** @param mechanism что ответила служба механизма, который живёт отдельно от приложения */
    suspend fun check(entry: KillerEntry, pids: List<Int>, mechanism: SwitchState?, isBeforeReboot: Boolean) = PackageCheck(
        packageName = entry.packageName,
        state = packages.state(entry.packageName),
        pids = pids,
        services = RunningServices.read(shell, PackageName.of(entry.packageName)),
        killsSinceBoot = entry.killsSinceBoot,
        switch = mechanism?.let { switches.orSettings(it, entry.signature!!.switchOff!!) },
        isBeforeReboot = isBeforeReboot,
    )
}
