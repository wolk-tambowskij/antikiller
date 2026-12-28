package ru.antikiller.app.killers

import ru.antikiller.adb.shell.PackageName
import ru.antikiller.adb.shell.ShellExecutor
import ru.antikiller.adb.system.PackageActivity

/** Что стало с отключённым приложением. Процесс и служба это разные факты, поэтому они показаны отдельно. */
data class PackageCheck(
    val packageName: String,
    val state: PackageState,
    val activity: PackageActivity,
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
            killsSinceBoot > 0 || activity.services.isNotEmpty() -> CheckVerdict.STILL_WORKS
            activity.pids.isNotEmpty() -> CheckVerdict.IDLE_PROCESS
            else -> CheckVerdict.OFF
        }
}

enum class CheckVerdict {
    /** Не запущен и никого не останавливает. */
    OFF,

    /** Процесс есть, но служба не работает и остановок нет. Удаление для пользователя возможно, но необязательно. */
    IDLE_PROCESS,

    /** Служба работает или остановки продолжаются. */
    STILL_WORKS,

    /** Приложение отключено, а его механизм работает. */
    SWITCH_IS_ON,

    /** Приложение снова включено: прошивка или обновление вернули его. */
    CAME_BACK,

    REBOOT_NEEDED,
}

class Checker(private val shell: ShellExecutor, private val packages: PackageControl, private val switches: SwitchControl) {

    suspend fun check(entry: KillerEntry, killsSinceBoot: Int, isBeforeReboot: Boolean) = PackageCheck(
        packageName = entry.packageName,
        state = packages.state(entry.packageName),
        activity = PackageActivity.read(shell, PackageName.of(entry.packageName)),
        killsSinceBoot = killsSinceBoot,
        switch = entry.signature?.switchOff?.let { switches.state(it) },
        isBeforeReboot = isBeforeReboot,
    )
}
