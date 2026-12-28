package ru.antikiller.analyzer.killers

import kotlinx.serialization.Serializable

/** Чем приложение останавливает другие. */
@Serializable
enum class KillCall(val method: String, val owner: String) {
    FORCE_STOP("forceStopPackage", "ActivityManager"),
    KILL_PIDS("killPids", "ActivityManager"),
    KILL_BACKGROUND("killBackgroundProcesses", "ActivityManager"),
    REMOVE_TASK("removeTask", "ActivityManager"),
    PROCESS_LIMIT("setProcessLimit", "ActivityManager"),
}

/** Что запускает остановку без участия владельца. */
@Serializable
enum class KillTrigger { SCREEN_OFF, IDLE, ALARM, JOB }

/**
 * Код, который сам, без нажатия, останавливает чужие приложения. Один вызов ничего не значит:
 * остановить приложение умеют и настройки, и заводской тест. Поэтому нужны и вызов, и повод.
 */
@Serializable
data class KillCode(
    val calls: Set<KillCall>,
    val triggers: Set<KillTrigger>,
    /** Компонент, с которого начинается остановка. */
    val component: String,
)
