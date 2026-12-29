package ru.antikiller.analyzer.killers

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.ReferenceType
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.DexClass
import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.apk.DexMethod
import ru.antikiller.analyzer.vm.Budget

/**
 * Ищет приложения, которые сами останавливают другие. Идёт от мест, куда управление попадает без
 * участия владельца (службы, приёмники, будильники, задания), и смотрит, дойдёт ли оно до остановки.
 * Экраны и кнопки не обходятся: остановка по нажатию это не киллер.
 */
class KillScan(
    apk: ApkArchive,
    maxLoadedDexBytes: Long = 64L shl 20,
    timeoutMillis: Long = 60_000,
    isCancelled: () -> Boolean = { false },
) {
    private val dex = DexClasses(apk, maxLoadedDexBytes)
    private val budget = Budget(System.nanoTime() + timeoutMillis * 1_000_000, isCancelled)

    /** @return `null`, если приложение само никого не останавливает */
    fun scan(): KillCode? {
        if (!mentionsKilling()) return null
        // Только имена: сам класс держал бы в памяти весь свой dex.
        val entries = ArrayList<Pair<String, String>>()
        dex.forEachDex { file ->
            for (definition in file.classes) {
                budget.checkCancelled()
                if (definition.methods.none { it.name in ENTRY_METHODS }) continue
                val type = dex.find(definition.type) ?: continue
                if (isLibrary(type.type) || isScreen(type.type)) continue
                type.methods.values.filter { isEntry(type, it) }.forEach { entries += type.type to it.signature }
            }
        }
        return entries.asSequence().takeWhile { !budget.isOver }.mapNotNull { (type, method) -> follow(type, method) }
            // Самое полное описание: одна и та же остановка видна из нескольких мест.
            .maxByOrNull { it.triggers.size * 10 + it.calls.size }
    }

    /** Дешёвая проверка по таблицам dex: тела методов у большинства приложений можно не читать. */
    private fun mentionsKilling(): Boolean {
        var found = false
        dex.forEachDex { file -> found = found || CALLS.keys.any { file.hasString(it) } }
        return found
    }

    private class Step(val method: DexMethod, val depth: Int)

    private fun follow(type: String, signature: String): KillCode? {
        val start = dex.find(type) ?: return null
        val entry = start.methods[signature] ?: return null
        val calls = LinkedHashSet<KillCall>()
        val triggers = LinkedHashSet<KillTrigger>()
        val seen = HashSet<String>()
        val queue = ArrayDeque<Step>()

        fun visit(method: DexMethod, depth: Int) {
            if (depth > MAX_DEPTH || !method.hasCode || isLibrary(method.owner.type) || isScreen(method.owner.type)) return
            if (seen.add(method.id)) queue += Step(method, depth)
        }

        visit(entry, 0)
        // Повод часто записан рядом: в подписке на гашение экрана или в соседнем методе службы.
        group(start).forEach { member -> member.methods.values.forEach { triggers += triggers(it) } }
        while (queue.isNotEmpty() && seen.size < MAX_METHODS && !budget.isOver) {
            val step = queue.removeFirst()
            var name: KillCall? = null
            var reflects = false
            for (instruction in step.method.body?.instructions.orEmpty()) {
                when (val reference = (instruction as? ReferenceInstruction)?.reference) {
                    is StringReference -> CALLS[reference.string]?.let { name = it }
                    is MethodReference -> {
                        killCall(reference)?.let(calls::add)
                        if (reference.definingClass == "Ljava/lang/Class;" && reference.name in REFLECTION) reflects = true
                        trigger(reference)?.let(triggers::add)
                        dex.resolve(reference.definingClass, DexClasses.signature(reference))?.let { visit(it, step.depth + 1) }
                    }
                    is TypeReference -> if (instruction.opcode == Opcode.NEW_INSTANCE) {
                        // Поток, сообщение или будильник вызовет уже система.
                        dex.find(reference.type)?.takeIf(::isCalledBySystem)?.methods?.values?.forEach { visit(it, step.depth + 1) }
                    }
                }
            }
            if (reflects) name?.let(calls::add)
        }
        return if (calls.isEmpty() || triggers.isEmpty()) null else KillCode(calls, triggers, className(start.type))
    }

    private fun triggers(method: DexMethod): Set<KillTrigger> {
        val result = HashSet<KillTrigger>()
        for (instruction in method.body?.instructions.orEmpty()) {
            when (val reference = (instruction as? ReferenceInstruction)?.reference) {
                is StringReference -> when (reference.string) {
                    "android.intent.action.SCREEN_OFF" -> result += KillTrigger.SCREEN_OFF
                    "android.os.action.DEVICE_IDLE_MODE_CHANGED", "android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED" -> result += KillTrigger.IDLE
                }
                is MethodReference -> trigger(reference)?.let(result::add)
            }
        }
        return result
    }

    private fun trigger(call: MethodReference): KillTrigger? = when (call.definingClass) {
        "Landroid/app/AlarmManager;" -> if (call.name.startsWith("set") && !call.name.startsWith("setTime")) KillTrigger.ALARM else null
        "Landroid/app/job/JobScheduler;" -> if (call.name == "schedule" || call.name == "enqueue") KillTrigger.JOB else null
        else -> null
    }

    private fun killCall(call: MethodReference): KillCall? =
        CALLS[call.name]?.takeIf { call.definingClass == "Landroid/app/${it.owner};" || call.definingClass == "Landroid/app/I${it.owner};" }

    private fun isEntry(type: DexClass, method: DexMethod): Boolean {
        val parents = ENTRY_METHODS[method.name] ?: return false
        return method.hasCode && (parents.any { dex.isSubtype(type.type, it) })
    }

    /** Класс вместе с вложенными и внешним: подписка на событие и ответ на него часто лежат в соседних. */
    private fun group(definition: DexClass): List<DexClass> {
        val outer = outer(definition.type)
        return listOfNotNull(dex.find(outer)) + dex.nested(definition, "${outer.removeSuffix(";")}$")
    }

    private fun outer(type: String): String {
        val cut = type.indexOf('$', type.lastIndexOf('/') + 2)
        return if (cut < 0) type else type.substring(0, cut) + ";"
    }

    private fun isScreen(type: String) = dex.lineage(outer(type)).any { it in SCREENS || it.endsWith("Activity;") || it.endsWith("Fragment;") }

    private fun isCalledBySystem(definition: DexClass) =
        definition.interfaces.any { it in CALLBACKS } || dex.lineage(definition.type).last() in CALLBACKS

    private fun isLibrary(type: String) = LIBRARIES.any(type::startsWith)

    private fun className(type: String) = type.removeSurrounding("L", ";").replace('/', '.')

    private fun DexBackedDexFile.hasString(text: String): Boolean {
        // Строки в dex отсортированы, поэтому хватает двоичного поиска.
        var low = 0
        var high = stringSection.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val order = stringSection[middle].compareTo(text)
            if (order == 0) return true
            if (order < 0) low = middle + 1 else high = middle - 1
        }
        return false
    }

    private companion object {
        const val MAX_DEPTH = 8
        const val MAX_METHODS = 3_000
        val CALLS = KillCall.entries.associateBy { it.method }
        val REFLECTION = setOf("getMethod", "getDeclaredMethod")

        const val SERVICE = "Landroid/app/Service;"
        val ENTRY_METHODS = mapOf(
            "onReceive" to listOf("Landroid/content/BroadcastReceiver;"),
            "onStartCommand" to listOf(SERVICE),
            "onStart" to listOf(SERVICE),
            "onHandleIntent" to listOf("Landroid/app/IntentService;"),
            "onStartJob" to listOf("Landroid/app/job/JobService;"),
            "onAlarm" to listOf("Landroid/app/AlarmManager\$OnAlarmListener;"),
        )
        val CALLBACKS = setOf(
            "Ljava/lang/Runnable;", "Ljava/lang/Thread;", "Ljava/util/concurrent/Callable;", "Landroid/os/Handler;",
            "Landroid/os/Handler\$Callback;", "Landroid/os/AsyncTask;", "Ljava/util/TimerTask;", "Landroid/app/AlarmManager\$OnAlarmListener;",
        )
        val SCREENS = setOf("Landroid/app/Activity;", "Landroid/app/Fragment;", "Landroid/view/View;", "Landroid/app/Dialog;")
        val LIBRARIES = listOf("Landroid/", "Landroidx/", "Lkotlin/", "Lkotlinx/", "Ljava/", "Lcom/google/android/material/")
    }
}
