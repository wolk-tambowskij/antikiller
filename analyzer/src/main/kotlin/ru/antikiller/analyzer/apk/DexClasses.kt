package ru.antikiller.analyzer.apk

import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedClassDef
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.dexbacked.DexBackedMethod
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import java.lang.ref.WeakReference

/**
 * Классы приложения. У сервисов Google десятки dex по 8–12 МБ: держать их в памяти телефона целиком
 * нельзя. Поэтому постоянно хранятся только хэши имён классов, а сами dex читаются по мере надобности
 * и вытесняются, когда вместе превышают [maxLoadedBytes].
 */
internal class DexClasses(private val apk: ApkArchive, private val maxLoadedBytes: Long) {

    private class Loaded(val file: DexBackedDexFile, val size: Long) {
        val byType: Map<String, DexBackedClassDef> by lazy { file.classes.associateBy { it.type } }
    }

    private val locations = apk.dexFiles()
    private val loaded = object : LinkedHashMap<Int, Loaded>(16, 0.75f, true) {}

    /** Вытесненное, но, возможно, ещё кому-то нужное: второй копии того же dex в памяти быть не должно. */
    private val evicted = HashMap<Int, WeakReference<DexBackedDexFile>>()
    private val hashes = arrayOfNulls<IntArray>(locations.size)
    private val classes = HashMap<String, DexClass?>()
    private val lineages = HashMap<String, List<String>>()
    private val staticOwners = HashMap<String, HashMap<String, String?>>()

    val isEmpty get() = locations.isEmpty()
    val totalBytes get() = locations.sumOf { it.size }

    fun find(type: String): DexClass? {
        if (!type.startsWith("L")) return null
        if (classes.containsKey(type)) return classes[type]
        if (classes.size > MAX_CLASSES) classes.clear()
        return locate(type).also { classes[type] = it }
    }

    private fun locate(type: String): DexClass? {
        val hash = type.hashCode()
        // Сначала уже загруженные dex: соседние классы почти всегда лежат рядом.
        val order = loaded.keys.toList().asReversed() + locations.indices.filter { it !in loaded }
        for (index in order) {
            if (hashesOf(index).binarySearch(hash) < 0) continue
            load(index).byType[type]?.let { return DexClass(it, index) }
        }
        return null
    }

    /** Классы, имя которых начинается с [prefix], из того же dex, что и [owner]. */
    fun nested(owner: DexClass, prefix: String): List<DexClass> =
        load(owner.dexIndex).byType.filterKeys { it.startsWith(prefix) }.keys.mapNotNull(::find)

    /** Обходит все dex по одному, например для поиска строк. */
    fun forEachDex(action: (DexBackedDexFile) -> Unit) = locations.indices.forEach { action(load(it).file) }

    private fun hashesOf(index: Int): IntArray = hashes[index] ?: run {
        val file = load(index).file
        val result = IntArray(file.classSection.size) { file.classSection[it].type.hashCode() }
        result.sort()
        result.also { hashes[index] = it }
    }

    private fun load(index: Int): Loaded = loaded[index] ?: run {
        val location = locations[index]
        makeRoom(location.size)
        val file = evicted.remove(index)?.get() ?: read(location)
        Loaded(file, location.size).also { loaded[index] = it }
    }

    private fun makeRoom(size: Long) {
        val iterator = loaded.entries.iterator()
        var total = loaded.values.sumOf { it.size } + size
        while (total > maxLoadedBytes && iterator.hasNext()) {
            val (index, old) = iterator.next()
            total -= old.size
            iterator.remove()
            evicted[index] = WeakReference(old.file)
            // Запомненный класс держит в памяти весь свой dex.
            classes.values.removeAll { it?.dexIndex == index }
        }
    }

    private fun read(location: DexLocation): DexBackedDexFile {
        val bytes = apk.read(location)
        return try {
            DexBackedDexFile(Opcodes.getDefault(), bytes)
        } catch (e: RuntimeException) {
            throw ApkFormatException("${location.name}: ${e.message}")
        }
    }

    /** Метод с учётом наследования внутри приложения. Для интерфейсов ищется реализация по умолчанию. */
    fun resolve(type: String, signature: String): DexMethod? {
        var current = find(type)
        var guard = 0
        while (current != null && guard++ < MAX_DEPTH) {
            current.methods[signature]?.let { if (it.hasCode || it.isNative) return it }
            current = current.superType?.let(::find)
        }
        current = find(type)
        guard = 0
        while (current != null && guard++ < MAX_DEPTH) {
            for (name in current.interfaces) {
                resolveDefault(name, signature, 0)?.let { return it }
            }
            current = current.superType?.let(::find)
        }
        return null
    }

    private fun resolveDefault(type: String, signature: String, depth: Int): DexMethod? {
        val definition = find(type) ?: return null
        definition.methods[signature]?.let { if (it.hasCode) return it }
        if (depth > MAX_DEPTH) return null
        return definition.interfaces.firstNotNullOfOrNull { resolveDefault(it, signature, depth + 1) }
    }

    /** Предки класса, начиная с него самого. Последним идёт первый класс не из приложения. */
    fun lineage(type: String): List<String> = lineages.getOrPut(type) {
        if (lineages.size > MAX_CLASSES) lineages.clear()
        buildList {
            var current: String? = type
            while (current != null && size < MAX_DEPTH) {
                add(current)
                current = find(current)?.superType
            }
        }
    }

    /** Класс, в котором объявлено статическое поле: команда может назвать и его наследника. */
    fun staticOwner(field: MethodBody.Field): String? = staticOwners.getOrPut(field.owner) { HashMap() }.getOrPut(field.key) {
        var pending = listOf(field.owner)
        repeat(MAX_INTERFACE_DEPTH) {
            pending.firstOrNull { type -> find(type)?.let { field.key in it.staticFields } == true }?.let { return@getOrPut it }
            pending = pending.flatMap { type -> find(type)?.let { listOfNotNull(it.superType) + it.interfaces }.orEmpty() }
        }
        null
    }

    fun isSubtype(type: String, ancestor: String): Boolean {
        if (type == ancestor || ancestor == OBJECT) return true
        val definition = find(type) ?: return false
        return definition.superType?.let { isSubtype(it, ancestor) } == true ||
            definition.interfaces.any { isSubtype(it, ancestor) }
    }

    companion object {
        const val OBJECT = "Ljava/lang/Object;"
        private const val MAX_DEPTH = 24
        private const val MAX_INTERFACE_DEPTH = 8
        private const val MAX_CLASSES = 20_000

        fun signature(reference: MethodReference) =
            reference.parameterTypes.joinToString("", "${reference.name}(", ")${reference.returnType}")
    }
}

internal class DexClass(val definition: DexBackedClassDef, val dexIndex: Int) {
    val type: String = definition.type
    val superType: String? = definition.superclass
    val interfaces: List<String> = definition.interfaces
    val methods: Map<String, DexMethod> by lazy {
        definition.methods.associate { method -> DexClasses.signature(method).let { it to DexMethod(this, method, it) } }
    }

    /** Имена и типы статических полей. */
    val staticFields: Set<String> by lazy { definition.staticFields.mapTo(HashSet()) { "${it.name}:${it.type}" } }

    override fun toString() = type
}

internal class DexMethod(val owner: DexClass, val method: DexBackedMethod, val signature: String) {
    val name: String = method.name
    val isStatic = method.accessFlags and 0x8 != 0
    val isNative = method.accessFlags and 0x100 != 0
    val isAbstract = method.accessFlags and 0x400 != 0
    val parameterTypes: List<String> = method.parameterTypes
    val returnType: String = method.returnType
    val hasCode get() = !isNative && !isAbstract
    val body: MethodBody? by lazy { method.implementation?.let(::MethodBody) }
    val id = "${owner.type}->$signature"

    override fun toString() = id
}
