package ru.antikiller.app.killers

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.antikiller.adb.system.Kill
import java.io.File
import java.io.IOException

/** Каким приложение было до первого изменения. */
@Serializable
data class Original(val state: PackageState, val switch: SwitchBackup? = null, val timeMillis: Long)

/** Что нужно помнить между запусками и перезагрузками. */
@Serializable
data class KillerMemory(
    /** Каким приложение было до первого изменения. */
    val originals: Map<String, Original> = emptyMap(),
    /** Приложения, которые владелец отключил здесь: если они снова включены, это сделал кто-то другой. */
    val disabled: Set<String> = emptySet(),
    /** Что изменилось и ждёт перезагрузки → номер загрузки, во время которой это сделано. */
    val awaitingReboot: Map<String, Int> = emptyMap(),
    /** Чей механизм владелец выключил, а само приложение оставил включённым. */
    val switchedOff: Set<String> = emptySet(),
    /** Владелец сбрасывал лимит: если он вернётся, об этом стоит сообщить. */
    val wasLimitReset: Boolean = false,
    /** Прошивка, на которой состояние сверялось в последний раз. */
    val fingerprint: String? = null,
) {
    fun remember(packageName: String, original: Original) =
        if (packageName in originals) this else copy(originals = originals + (packageName to original))

    fun disabled(packageName: String, boot: Int) =
        copy(disabled = disabled + packageName, awaitingReboot = awaitingReboot + (packageName to boot))

    fun enabled(packageName: String, boot: Int) =
        copy(
            originals = originals - packageName, disabled = disabled - packageName, switchedOff = switchedOff - packageName,
            awaitingReboot = awaitingReboot + (packageName to boot),
        )

    fun forgotten(packageName: String) =
        copy(
            originals = originals - packageName, disabled = disabled - packageName, switchedOff = switchedOff - packageName,
            awaitingReboot = awaitingReboot - packageName,
        )

    fun switched(packageName: String, isOn: Boolean) = when {
        !isOn -> copy(switchedOff = switchedOff + packageName)
        // Прежнее состояние отключённого приложения ещё понадобится, когда его будут включать.
        packageName in disabled -> copy(switchedOff = switchedOff - packageName)
        else -> copy(switchedOff = switchedOff - packageName, originals = originals - packageName)
    }

    /** Состояние прочитано: сделанное до последней перезагрузки больше ничего не ждёт. */
    fun checked(boot: Int, fingerprint: String) =
        copy(awaitingReboot = awaitingReboot.filterValues { it == boot }, fingerprint = fingerprint)
}

/** Журналы завершений короткие, поэтому записи копятся здесь. */
@Serializable
data class KillHistory(val kills: List<Kill> = emptyList(), val screenOffs: List<Long> = emptyList()) {

    fun plus(newKills: List<Kill>, newScreenOffs: List<Long>, now: Long): KillHistory {
        val oldest = now - KEEP_MILLIS
        val known = LinkedHashMap<Triple<String, Int, Long>, Kill>()
        for (kill in kills + newKills) {
            if (kill.timeMillis < oldest) continue
            val key = Triple(kill.victim, kill.pid, kill.timeMillis)
            // Имя инициатора могло стать известно не сразу или, наоборот, пропасть из короткого журнала.
            if (known[key]?.by == null) known[key] = kill
        }
        return KillHistory(
            known.values.sortedBy { it.timeMillis }.takeLast(MAX_KILLS),
            (screenOffs + newScreenOffs).filter { it >= oldest }.distinct().sorted().takeLast(MAX_SCREEN_OFFS),
        )
    }
}

private const val KEEP_MILLIS = 30L * 24 * 60 * 60 * 1000
private const val MAX_KILLS = 5_000
private const val MAX_SCREEN_OFFS = 2_000

/** Значение в файле. Повреждённый файл равносилен пустому. */
class SavedValue<T>(private val file: File, private val serializer: KSerializer<T>, default: T) {

    @Volatile
    private var isLoaded = false

    @Volatile
    private var current: T = default

    val value: T
        get() {
            if (!isLoaded) load()
            return current
        }

    @Synchronized
    private fun load() {
        if (isLoaded) return
        try {
            current = JSON.decodeFromString(serializer, file.readText())
        } catch (_: IOException) {
        } catch (_: IllegalArgumentException) {
        }
        isLoaded = true
    }

    /** @throws IOException если записать не удалось: тогда и менять на телефоне ничего нельзя */
    @Synchronized
    fun update(change: (T) -> T) {
        val updated = change(value)
        if (updated == current) return
        file.parentFile?.mkdirs()
        val fresh = File(file.path + ".new")
        fresh.writeText(JSON.encodeToString(serializer, updated))
        if (!fresh.renameTo(file)) throw IOException("cannot replace $file")
        current = updated
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
