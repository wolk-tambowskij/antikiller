package ru.antikiller.analyzer.vm

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.SwitchPayload
import com.android.tools.smali.dexlib2.iface.instruction.ThreeRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.ArrayPayload
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.iface.value.BooleanEncodedValue
import com.android.tools.smali.dexlib2.iface.value.ByteEncodedValue
import com.android.tools.smali.dexlib2.iface.value.CharEncodedValue
import com.android.tools.smali.dexlib2.iface.value.DoubleEncodedValue
import com.android.tools.smali.dexlib2.iface.value.EncodedValue
import com.android.tools.smali.dexlib2.iface.value.FloatEncodedValue
import com.android.tools.smali.dexlib2.iface.value.IntEncodedValue
import com.android.tools.smali.dexlib2.iface.value.LongEncodedValue
import com.android.tools.smali.dexlib2.iface.value.ShortEncodedValue
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import com.android.tools.smali.dexlib2.iface.value.TypeEncodedValue
import ru.antikiller.analyzer.Device
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.Signal
import ru.antikiller.analyzer.SignalKind
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.AppManifest
import ru.antikiller.analyzer.apk.AppResources
import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.apk.DexMethod
import ru.antikiller.analyzer.apk.MethodBody
import ru.antikiller.analyzer.codes.SignalRules
import java.util.concurrent.CancellationException

/** Приложение, код которого исполняется. */
internal class Program(
    val apk: ApkArchive,
    val manifest: AppManifest,
    val dex: DexClasses,
    val resources: AppResources,
    val device: Device,
    val budget: Budget,
) {
    val rules = SignalRules()
}

internal class Thrown(val type: String, val value: Value) : RuntimeException(null, null, false, false)

internal class Stopped : RuntimeException(null, null, false, false)

/**
 * Исполняет байт-код приложения понарошку: ничего на телефоне не вызывает, а библиотечные методы
 * подменяет упрощёнными ([Library]). Чего не знает, помечает как [Unknown] и идёт дальше.
 *
 * Один экземпляр выполняет один прогон в одних условиях ([world]).
 */
internal class Machine(val program: Program, val world: World, private val codePattern: Regex = PLAIN_CODE) {

    val trace = Trace()
    private val library = Library(this)
    private val statics = HashMap<String, HashMap<String, Value>>()
    private val frames = ArrayList<Frame>()
    private val visits = HashMap<String, Int>()

    private class Frame(val method: DexMethod, val body: MethodBody, val self: Value?) {
        /** Откуда вызван метод: пока он выполняется, это не меняется. Нужно не каждому, поэтому заполняется по требованию. */
        var callers: String? = null
        val registers = arrayOfNulls<Value>(body.registerCount)
        var index = 0
        var result: Value = ZERO
        var caught: Value = ZERO
    }

    /** Запускает [action] и гасит всё, чем может закончиться прогон чужого кода. */
    fun run(action: Machine.() -> Unit): Trace {
        try {
            action()
        } catch (_: Stopped) {
            trace.isStopped = true
        } catch (_: Thrown) {
            // Исключение дошло до системы: на телефоне приложение просто закрылось бы.
        }
        return trace
    }

    /**
     * Доставляет приёмнику набранный код, как это сделала бы система.
     * [code] null означает «какой-то код, не равный ни одному из известных программе».
     */
    fun deliver(receiver: String, action: String, scheme: String, code: String?) {
        callByName(create(receiver), "onReceive", Unknown(Library.CONTEXT), dialedIntent(action, scheme, code))
    }

    /** То же, но сразу настоящему обработчику, в обход приёмника-обёртки. */
    fun deliver(handler: DexMethod, action: String, scheme: String, code: String?) {
        val self = if (handler.isStatic) emptyList() else listOf(Unknown(handler.owner.type))
        invoke(handler, self + handler.parameterTypes.map { if (it == INTENT) dialedIntent(action, scheme, code) else Unknown(it) })
    }

    private fun dialedIntent(action: String, scheme: String, code: String?): Value {
        val address = "$scheme://"
        return library.newIntent(action, if (code == null) Dialed(address) else Text(address + code, Origin.Dialed))
    }

    /**
     * Вызывает метод «Телефона», подставив набранный номер вместо строковых параметров.
     * [text] null означает номер, не равный ни одному из известных программе.
     */
    fun probe(method: DexMethod, text: String?) {
        val dialed = if (text == null) Dialed() else Text(text, Origin.Dialed)
        val self = if (method.isStatic) emptyList() else listOf(Unknown(method.owner.type))
        invoke(method, self + method.parameterTypes.map { if (it in STRING_TYPES) dialed else Unknown(it) })
    }

    /** Строка из статического поля, например путь к файлу в `/sys`, выбранный по модели телефона. */
    fun staticText(field: FieldReference): String? = textOf(readStatic(MethodBody.Field(field)))

    // region Вызовы

    fun invoke(method: DexMethod, arguments: List<Value>): Value {
        if (method.isNative) {
            signal(SignalKind.NATIVE_CODE, method.name)
            return Unknown(method.returnType, arguments.any { dependsOnDialed(it) })
        }
        val body = method.body ?: return Unknown(method.returnType)
        if (frames.size >= MAX_DEPTH) throw Stopped()
        if (method.isStatic) initialize(method.owner.type)
        val frame = Frame(method, body, arguments.firstOrNull())
        val parameters = if (method.isStatic) method.parameterTypes else listOf(DexClasses.OBJECT) + method.parameterTypes
        var register = body.registerCount - parameters.sumOf { width(it) }
        parameters.forEachIndexed { index, type ->
            frame.registers[register] = arguments.getOrNull(index) ?: Unknown(type)
            register += width(type)
        }
        frames.add(frame)
        try {
            return execute(frame)
        } finally {
            frames.removeAt(frames.lastIndex)
        }
    }

    /** Вызывает метод объекта приложения по имени и числу аргументов: так система зовёт `run`, `test`, `onClick`. */
    fun callByName(target: Value, name: String, vararg arguments: Value): Value? {
        val type = typeOf(target) ?: return null
        for (ancestor in program.dex.lineage(type)) {
            val method = program.dex.find(ancestor)?.methods?.values
                ?.firstOrNull { it.name == name && it.hasCode && !it.isStatic && it.parameterTypes.size == arguments.size }
                ?: continue
            return invoke(method, listOf(target) + arguments)
        }
        return null
    }

    fun create(type: String, vararg arguments: Value): Value {
        val instance = Instance(type)
        initialize(type)
        val constructor = program.dex.find(type)?.methods?.values
            ?.firstOrNull { it.name == "<init>" && it.parameterTypes.size == arguments.size }
        if (constructor != null) invoke(constructor, listOf(instance) + arguments)
        return instance
    }

    private fun invoke(instruction: Instruction, frame: Frame): Value {
        val call = frame.body.call(frame.index) ?: return Unknown(DexClasses.OBJECT)
        val isStatic = instruction.opcode == Opcode.INVOKE_STATIC || instruction.opcode == Opcode.INVOKE_STATIC_RANGE
        val arguments = arguments(instruction, frame, call, isStatic)
        if (isStatic) library.createImmutable(call.owner, call.name, arguments)?.let { return it }
        val dex = program.dex
        val target = when (instruction.opcode) {
            Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE, Opcode.INVOKE_DIRECT, Opcode.INVOKE_DIRECT_RANGE ->
                dex.resolve(call.owner, call.signature)
            Opcode.INVOKE_SUPER, Opcode.INVOKE_SUPER_RANGE ->
                frame.method.owner.superType?.let { dex.resolve(it, call.signature) }
            else -> {
                val runtime = typeOf(arguments[0])
                val exact = runtime?.let { dex.resolve(it, call.signature) }
                // У неизвестного объекта точный класс не виден, берём объявленный.
                exact ?: if (runtime == null || arguments[0] is Unknown) dex.resolve(call.owner, call.signature) else null
            }
        }
        observeCall(target?.owner?.type ?: call.owner, call.name, arguments)
        if (target != null) return invoke(target, arguments)
        val owner = dex.lineage(call.owner).last()
        return library(owner, call.name, call.returnType, arguments, call.parameterTypes)
    }

    /** Библиотечный метод. Ошибка в подмене не должна ронять разбор: результат просто неизвестен. */
    fun library(
        owner: String,
        name: String,
        returnType: String,
        arguments: List<Value>,
        /** Объявленные типы параметров без самого объекта. Пусто: неизвестны, метод вызван через отражение. */
        types: List<String> = emptyList(),
    ): Value = try {
        library.call(owner, name, returnType, arguments, types)
    } catch (e: Thrown) {
        throw e
    } catch (e: Stopped) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        Unknown(returnType, arguments.any { dependsOnDialed(it) })
    }

    private fun arguments(instruction: Instruction, frame: Frame, call: MethodBody.Call, isStatic: Boolean): List<Value> {
        val registers = when (instruction) {
            is RegisterRangeInstruction -> List(instruction.registerCount) { instruction.startRegister + it }
            is FiveRegisterInstruction -> listOf(
                instruction.registerC, instruction.registerD, instruction.registerE, instruction.registerF, instruction.registerG,
            ).take(instruction.registerCount)
            else -> emptyList()
        }
        val types = if (isStatic) call.parameterTypes else listOf(call.owner) + call.parameterTypes
        var position = 0
        return types.map { type ->
            val value = registers.getOrNull(position)?.let { frame.registers[it] }
            position += width(type)
            value ?: Unknown(type)
        }
    }

    private fun observeCall(owner: String, name: String, arguments: List<Value>) {
        program.rules.ofCall(owner, name) {
            arguments.mapNotNull { textOf(it) ?: ((it as? Instance)?.content as? FilePath)?.path }
        }?.let { (kind, what) -> signal(kind, what) }
    }

    fun signal(kind: SignalKind, what: String) {
        val where = frames.lastOrNull()?.method?.owner?.type.orEmpty()
        trace.signals += Signal(kind, simpleName(where), what)
    }

    // endregion

    // region Условия

    /** Место развилки вместе с несколькими вызвавшими его методами. */
    private fun site(detail: String = ""): String {
        val frame = frames.lastOrNull() ?: return detail
        val callers = frame.callers ?: frames.subList(maxOf(0, frames.lastIndex - SITE_DEPTH), frames.lastIndex)
            .joinToString("") { "${it.method.id}@${it.index}>" }.also { frame.callers = it }
        return "$callers${frame.method.id}@${frame.index}$detail"
    }

    /** Отмечает, что исход зависел от свойства телефона. */
    fun dependsOn(origin: Origin?, outcome: Boolean, detail: String, flip: String) {
        val fact = (origin as? Origin.Fact)?.fact ?: return
        trace.choices += Choice.OfFact(site("|$detail"), outcome, fact, flip)
    }

    fun factOutcome(fact: DeviceFact, outcome: Boolean, flip: String) = dependsOn(Origin.Fact(fact), outcome, "", flip)

    /** Истинность значения: не ноль и не null. */
    fun isTrue(value: Value): Boolean = when (value) {
        is IntValue -> {
            val outcome = value.value != 0
            dependsOn(value.origin, outcome, "bool", if (outcome) "0" else "1")
            outcome
        }
        is Unknown -> guess(value)
        else -> true
    }

    private fun guess(value: Unknown): Boolean {
        if (value.dialed) trace.isOpaque = true
        if (isContext(value.type)) return true
        // Объекты считаем существующими, флаги снятыми: так чаще всего и бывает.
        val isObject = value.type.startsWith("L") || value.type.startsWith("[")
        return guess(isObject)
    }

    private fun guess(default: Boolean): Boolean {
        val site = site()
        val count = (visits[site] ?: 0) + 1
        visits[site] = count
        val outcome = world.branches[site] ?: default
        if (count == 1) trace.choices += Choice.OfBranch(site, outcome)
        // Цикл по неизвестным данным: после нескольких кругов выходим.
        return if (count > MAX_LOOP) !outcome else outcome
    }

    fun equal(left: Value, right: Value): Value {
        val leftNull = isNull(left)
        val rightNull = isNull(right)
        if (leftNull || rightNull) {
            if (leftNull && rightNull) return ONE
            val other = if (leftNull) right else left
            return if (other is Unknown && !isContext(other.type)) Unknown("Z", other.dialed) else ZERO
        }
        val a = unwrap(left)
        val b = unwrap(right)
        return when {
            a is Dialed && b is Dialed -> bool(a.prefix == b.prefix && a.suffix == b.suffix)
            a is Dialed && b is Text -> matchDialed(a, b.value)
            b is Dialed && a is Text -> matchDialed(b, a.value)
            a is DialedNumber && b is IntValue -> matchNumber(b.value)
            b is DialedNumber && a is IntValue -> matchNumber(a.value)
            a is HashValue && b is IntValue -> matchHash(a, listOf(b.value)).let { ZERO }
            b is HashValue && a is IntValue -> matchHash(b, listOf(a.value)).let { ZERO }
            a is Text && b is Text -> {
                val outcome = a.value == b.value
                if (a.origin is Origin.Fact) dependsOn(a.origin, outcome, b.value, if (outcome) OTHER else b.value)
                else dependsOn(b.origin, outcome, a.value, if (outcome) OTHER else a.value)
                bool(outcome)
            }
            a is IntValue && b is IntValue -> {
                val outcome = a.value == b.value
                val (fact, constant) = if (a.origin is Origin.Fact) a.origin to b.value else b.origin to a.value
                dependsOn(fact, outcome, "$constant", if (outcome) "${constant + 1}" else "$constant")
                bool(outcome)
            }
            a is LongValue && b is LongValue -> bool(a.value == b.value)
            a is ClassValue && b is ClassValue -> bool(a.type == b.type)
            a is Unknown || b is Unknown -> Unknown("Z", dependsOnDialed(a) || dependsOnDialed(b))
            a is Instance && b is Instance && a.content is UriText && b.content is UriText ->
                equal((a.content as UriText).text, (b.content as UriText).text)
            else -> bool(a === b)
        }
    }

    fun matchDialed(dialed: Dialed, text: String): Value {
        dialed.codeFor(text)?.let(::found)
        return ZERO
    }

    private fun matchNumber(number: Int): Value {
        if (number >= 0) found(number.toString())
        return ZERO
    }

    fun found(code: String) {
        if (codePattern.matches(code)) trace.compared.getOrPut(code, ::handler)
    }

    /** Класс, который сейчас проверяет код: ближайший с настоящим именем, а не сокращённым при сборке. */
    private fun handler(): String? = frames.asReversed().firstNotNullOfOrNull { frame ->
        val self = if (frame.method.isStatic) null else frame.self as? Instance
        listOfNotNull(self?.type, frame.method.owner.type).firstOrNull { program.dex.find(it) != null && isReadable(it) }
    }

    /** `switch` по хэшу: подходящие строки берём из того же метода, где он стоит. */
    private fun matchHash(hash: HashValue, keys: List<Int>) {
        val strings = frames.last().body.strings
        for (key in keys) {
            for (text in strings) if (text.hashCode() == key) equal(hash.source, Text(text))
        }
    }

    // endregion

    // region Статические поля

    private fun initialize(type: String) {
        if (type in statics) return
        val definition = program.dex.find(type) ?: return
        definition.superType?.let(::initialize)
        val fields = HashMap<String, Value>()
        statics[type] = fields
        for (field in definition.definition.staticFields) {
            field.initialValue?.let { fields[key(field)] = decode(it) }
        }
        val method = definition.methods["<clinit>()V"] ?: return
        try {
            invoke(method, emptyList())
        } catch (_: Thrown) {
            // Класс не загрузился; дальше его поля будут с начальными значениями.
        }
    }

    private fun decode(value: EncodedValue): Value = when (value) {
        is StringEncodedValue -> Text(value.value)
        is IntEncodedValue -> IntValue(value.value)
        is BooleanEncodedValue -> bool(value.value)
        is LongEncodedValue -> LongValue(value.value)
        is ByteEncodedValue -> IntValue(value.value.toInt())
        is ShortEncodedValue -> IntValue(value.value.toInt())
        is CharEncodedValue -> IntValue(value.value.code)
        is FloatEncodedValue -> FloatValue(value.value)
        is DoubleEncodedValue -> DoubleValue(value.value)
        is TypeEncodedValue -> ClassValue(value.value)
        else -> ZERO
    }

    private fun readStatic(field: MethodBody.Field): Value {
        val owner = program.dex.staticOwner(field) ?: return library.staticField(field.owner, field.name, field.type)
        initialize(owner)
        statics[owner]?.get(field.key)?.let { return it }
        // Контекст приложения записывает система при запуске, до приёмника; здесь этого не было.
        if (isContext(field.type)) return Unknown(field.type)
        return defaultValue(field.type)
    }

    private fun writeStatic(field: MethodBody.Field, value: Value) {
        val owner = program.dex.staticOwner(field) ?: return
        initialize(owner)
        statics.getOrPut(owner) { HashMap() }[field.key] = value
    }

    private fun readField(target: Value, field: MethodBody.Field): Value {
        val key = field.key
        return when (target) {
            is Instance -> target.fields[key] ?: when {
                isContext(field.type) -> Unknown(field.type)
                program.dex.find(field.owner) != null || field.type.length == 1 -> defaultValue(field.type)
                else -> Unknown(field.type)
            }
            is Unknown -> target.fields.getOrPut(key) { Unknown(field.type, target.dialed) }
            else -> Unknown(field.type)
        }
    }

    private fun writeField(target: Value, field: MethodBody.Field, value: Value) {
        when (target) {
            is Instance -> target.fields[field.key] = value
            is Unknown -> target.fields[field.key] = value
            else -> Unit
        }
    }

    private fun key(field: FieldReference) = "${field.name}:${field.type}"

    // endregion

    // region Исполнение

    private fun execute(frame: Frame): Value {
        val body = frame.body
        while (true) {
            if (++trace.steps > MAX_STEPS || trace.steps % STEPS_PER_CHECK == 0 && program.budget.isOver) throw Stopped()
            val index = frame.index
            val instruction = body.instructions[index]
            try {
                val next = step(frame, instruction)
                if (next == RETURN) return frame.result
                frame.index = next
            } catch (e: Thrown) {
                val handler = body.handlers(index).firstOrNull { (type, _) -> type == null || catches(type, e.type) } ?: throw e
                frame.caught = e.value
                frame.index = body.indexAt(handler.second)
            }
        }
    }

    /** Выполняет команду и возвращает номер следующей или [RETURN]. */
    private fun step(frame: Frame, instruction: Instruction): Int {
        val registers = frame.registers
        val next = frame.index + 1
        fun a() = (instruction as OneRegisterInstruction).registerA
        fun b() = (instruction as TwoRegisterInstruction).registerB
        fun c() = (instruction as ThreeRegisterInstruction).registerC
        fun get(register: Int): Value = registers[register] ?: Unknown(DexClasses.OBJECT)
        fun set(value: Value): Int {
            registers[a()] = value
            return next
        }
        fun jump(offset: Int = (instruction as OffsetInstruction).codeOffset) =
            frame.body.indexAt(frame.body.address(frame.index) + offset)
        fun branch(condition: Boolean) = if (condition) jump() else next
        fun field() = frame.body.field(frame.index)
        fun type() = ((instruction as ReferenceInstruction).reference as TypeReference).type

        return when (val opcode = instruction.opcode) {
            Opcode.MOVE, Opcode.MOVE_FROM16, Opcode.MOVE_16, Opcode.MOVE_WIDE, Opcode.MOVE_WIDE_FROM16, Opcode.MOVE_WIDE_16,
            Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16 -> set(get(b()))
            Opcode.MOVE_RESULT, Opcode.MOVE_RESULT_WIDE, Opcode.MOVE_RESULT_OBJECT -> set(frame.result)
            Opcode.MOVE_EXCEPTION -> set(frame.caught)

            Opcode.RETURN_VOID, Opcode.RETURN_VOID_BARRIER, Opcode.RETURN_VOID_NO_BARRIER -> {
                frame.result = ZERO
                RETURN
            }
            Opcode.RETURN, Opcode.RETURN_WIDE, Opcode.RETURN_OBJECT -> {
                frame.result = get(a())
                RETURN
            }

            Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16 ->
                set(IntValue((instruction as NarrowLiteralInstruction).narrowLiteral))
            Opcode.CONST_WIDE_16, Opcode.CONST_WIDE_32, Opcode.CONST_WIDE, Opcode.CONST_WIDE_HIGH16 ->
                set(LongValue((instruction as WideLiteralInstruction).wideLiteral))
            Opcode.CONST_STRING, Opcode.CONST_STRING_JUMBO -> {
                val text = ((instruction as ReferenceInstruction).reference as StringReference).string
                SignalRules.ofString(text)?.let { (kind, what) -> signal(kind, what) }
                set(Text(text))
            }
            Opcode.CONST_CLASS -> set(ClassValue(type()))

            Opcode.CHECK_CAST -> next
            Opcode.INSTANCE_OF -> set(instanceOf(get(b()), type()))
            Opcode.ARRAY_LENGTH -> set((get(b()) as? ArrayValue)?.let { IntValue(it.items.size) } ?: Unknown("I"))
            Opcode.NEW_INSTANCE -> {
                initialize(type())
                set(Instance(type()))
            }
            Opcode.NEW_ARRAY -> {
                val size = intOf(get(b()))
                set(if (size != null && size in 0..MAX_ARRAY) ArrayValue(type(), Array(size) { defaultValue(type().drop(1)) }) else Unknown(type()))
            }
            Opcode.FILLED_NEW_ARRAY, Opcode.FILLED_NEW_ARRAY_RANGE -> {
                val list = when (instruction) {
                    is RegisterRangeInstruction -> List(instruction.registerCount) { get(instruction.startRegister + it) }
                    is FiveRegisterInstruction -> listOf(
                        instruction.registerC, instruction.registerD, instruction.registerE, instruction.registerF, instruction.registerG,
                    ).take(instruction.registerCount).map(::get)
                    else -> emptyList()
                }
                frame.result = ArrayValue(type(), list.toTypedArray())
                next
            }
            Opcode.FILL_ARRAY_DATA -> {
                val payload = frame.body.instructions[jump()] as? ArrayPayload
                (get(a()) as? ArrayValue)?.let { array ->
                    payload?.arrayElements?.forEachIndexed { index, number ->
                        if (index < array.items.size) {
                            array.items[index] = if (payload.elementWidth == 8) LongValue(number.toLong()) else IntValue(number.toInt())
                        }
                    }
                }
                next
            }

            Opcode.THROW -> {
                val value = get(a())
                throw Thrown(typeOf(value) ?: THROWABLE, value)
            }

            Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32 -> jump()
            Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH -> switch(frame, get(a()), jump())

            Opcode.IF_EQ -> branch(isTrue(equal(get(a()), get(b()))))
            Opcode.IF_NE -> branch(!isTrue(equal(get(a()), get(b()))))
            Opcode.IF_LT -> branch(isLess(get(a()), get(b())))
            Opcode.IF_GE -> branch(!isLess(get(a()), get(b())))
            Opcode.IF_GT -> branch(isLess(get(b()), get(a())))
            Opcode.IF_LE -> branch(!isLess(get(b()), get(a())))
            Opcode.IF_EQZ -> branch(!isTrue(get(a())))
            Opcode.IF_NEZ -> branch(isTrue(get(a())))
            Opcode.IF_LTZ -> branch(isLess(get(a()), ZERO))
            Opcode.IF_GEZ -> branch(!isLess(get(a()), ZERO))
            Opcode.IF_GTZ -> branch(isLess(ZERO, get(a())))
            Opcode.IF_LEZ -> branch(!isLess(ZERO, get(a())))

            Opcode.AGET, Opcode.AGET_WIDE, Opcode.AGET_OBJECT, Opcode.AGET_BOOLEAN, Opcode.AGET_BYTE, Opcode.AGET_CHAR,
            Opcode.AGET_SHORT -> {
                val array = get(b())
                val item = (array as? ArrayValue)?.let { list -> intOf(get(c()))?.let { list.items.getOrNull(it) } }
                set(item ?: Unknown(elementType(array, opcode), dependsOnDialed(array)))
            }
            Opcode.APUT, Opcode.APUT_WIDE, Opcode.APUT_OBJECT, Opcode.APUT_BOOLEAN, Opcode.APUT_BYTE, Opcode.APUT_CHAR,
            Opcode.APUT_SHORT -> {
                val array = get(b()) as? ArrayValue
                val index = intOf(get(c()))
                if (array != null && index != null && index in array.items.indices) array.items[index] = get(a())
                next
            }

            Opcode.IGET, Opcode.IGET_WIDE, Opcode.IGET_OBJECT, Opcode.IGET_BOOLEAN, Opcode.IGET_BYTE, Opcode.IGET_CHAR,
            Opcode.IGET_SHORT -> set(readField(get(b()), field()))
            Opcode.IPUT, Opcode.IPUT_WIDE, Opcode.IPUT_OBJECT, Opcode.IPUT_BOOLEAN, Opcode.IPUT_BYTE, Opcode.IPUT_CHAR,
            Opcode.IPUT_SHORT -> {
                writeField(get(b()), field(), get(a()))
                next
            }
            Opcode.SGET, Opcode.SGET_WIDE, Opcode.SGET_OBJECT, Opcode.SGET_BOOLEAN, Opcode.SGET_BYTE, Opcode.SGET_CHAR,
            Opcode.SGET_SHORT -> set(readStatic(field()))
            Opcode.SPUT, Opcode.SPUT_WIDE, Opcode.SPUT_OBJECT, Opcode.SPUT_BOOLEAN, Opcode.SPUT_BYTE, Opcode.SPUT_CHAR,
            Opcode.SPUT_SHORT -> {
                writeStatic(field(), get(a()))
                next
            }

            Opcode.INVOKE_VIRTUAL, Opcode.INVOKE_SUPER, Opcode.INVOKE_DIRECT, Opcode.INVOKE_STATIC, Opcode.INVOKE_INTERFACE,
            Opcode.INVOKE_VIRTUAL_RANGE, Opcode.INVOKE_SUPER_RANGE, Opcode.INVOKE_DIRECT_RANGE, Opcode.INVOKE_STATIC_RANGE,
            Opcode.INVOKE_INTERFACE_RANGE -> {
                frame.result = invoke(instruction, frame)
                next
            }

            Opcode.NOP, Opcode.MONITOR_ENTER, Opcode.MONITOR_EXIT -> next

            else -> when {
                opcode.setsRegister() -> set(Arithmetic.compute(instruction, ::get))
                opcode.setsResult() -> {
                    frame.result = Unknown(DexClasses.OBJECT)
                    next
                }
                else -> next
            }
        }
    }

    private fun switch(frame: Frame, value: Value, payloadIndex: Int): Int {
        val elements = (frame.body.instructions[payloadIndex] as SwitchPayload).switchElements
        val address = frame.body.address(frame.index)
        fun go(offset: Int) = frame.body.indexAt(address + offset)
        when (val key = unwrap(value)) {
            is IntValue -> {
                val hit = elements.firstOrNull { it.key == key.value }
                val fact = key.origin as? Origin.Fact
                if (fact != null) {
                    // Для перебора вариантов прошивки важны все ветки, а не только сработавшая.
                    for (element in elements) if (element.key != key.value) dependsOn(fact, false, "${element.key}", "${element.key}")
                }
                return if (hit != null) go(hit.offset) else frame.index + 1
            }
            is DialedNumber -> elements.forEach { matchNumber(it.key) }
            is HashValue -> {
                matchHash(key, elements.map { it.key })
                val text = (key.source as? Text)?.value ?: return frame.index + 1
                return elements.firstOrNull { it.key == text.hashCode() }?.let { go(it.offset) } ?: (frame.index + 1)
            }
            else -> {
                if (dependsOnDialed(key)) trace.isOpaque = true
                for (element in elements) if (guess(false)) return go(element.offset)
            }
        }
        return frame.index + 1
    }

    private fun isLess(left: Value, right: Value): Boolean {
        val a = unwrap(left)
        val b = unwrap(right)
        if (a is IntValue && b is IntValue) {
            val outcome = a.value < b.value
            if (a.origin is Origin.Fact) dependsOn(a.origin, outcome, "<${b.value}", "${if (outcome) b.value else b.value - 1}")
            else dependsOn(b.origin, outcome, ">${a.value}", "${if (outcome) a.value else a.value + 1}")
            return outcome
        }
        if (dependsOnDialed(a) || dependsOnDialed(b)) trace.isOpaque = true
        return guess(false)
    }

    private fun instanceOf(value: Value, type: String): Value {
        if (isNull(value)) return ZERO
        val actual = typeOf(value) ?: return Unknown("Z")
        if (value !is Unknown && program.dex.isSubtype(actual, type)) return ONE
        val bothFromApp = program.dex.find(actual) != null && program.dex.find(type) != null
        if (value !is Unknown && bothFromApp) return ZERO
        if (value is Text || value is Dialed) return bool(type in STRING_TYPES)
        return Unknown("Z")
    }

    private fun catches(handler: String, thrown: String): Boolean {
        if (handler == thrown || handler == THROWABLE) return true
        if (program.dex.isSubtype(thrown, handler)) return true
        val library = program.dex.lineage(thrown).last()
        return handler == library || handler in (ANCESTORS[library] ?: DEFAULT_ANCESTORS)
    }

    // endregion

    fun typeOf(value: Value): String? = when (value) {
        is Instance -> value.type
        is Unknown -> value.type.takeIf { it.startsWith("L") }
        is Text, is Dialed -> STRING
        is ClassValue -> "Ljava/lang/Class;"
        is ArrayValue -> value.type
        else -> null
    }

    fun isContext(type: String): Boolean {
        if (type.length < 2) return false
        return program.dex.lineage(type).last() in CONTEXTS
    }

    fun isFromApp(type: String) = program.dex.find(type) != null

    private fun elementType(array: Value, opcode: Opcode): String {
        val type = typeOf(array) ?: (array as? Unknown)?.type
        if (type != null && type.startsWith("[")) return type.drop(1)
        return if (opcode == Opcode.AGET_OBJECT) DexClasses.OBJECT else "I"
    }

    companion object {
        const val STRING = "Ljava/lang/String;"
        const val INTENT = "Landroid/content/Intent;"
        const val THROWABLE = "Ljava/lang/Throwable;"

        /** Значение, которого нет ни в одной прошивке: «что угодно другое». */
        const val OTHER = "\u0001other"

        /** Код без обвязки, каким его получает приёмник. */
        val PLAIN_CODE = Regex("""\d{1,15}""")

        private const val RETURN = -1
        private const val MAX_STEPS = 100_000
        private const val STEPS_PER_CHECK = 512
        private const val MAX_DEPTH = 60

        private const val MAX_SHORT_NAME = 3

        /** Обфускатор даёт классам имена из одной-трёх букв или складывает их в пустой пакет. */
        fun isReadable(type: String) = '/' in type && type.removeSuffix(";").substringAfterLast('/').length > MAX_SHORT_NAME
        private const val MAX_LOOP = 3
        private const val MAX_ARRAY = 100_000
        private const val SITE_DEPTH = 4
        private val STRING_TYPES = setOf(STRING, "Ljava/lang/CharSequence;", "Ljava/lang/Comparable;", DexClasses.OBJECT)
        private val CONTEXTS = setOf(
            "Landroid/content/Context;", "Landroid/content/ContextWrapper;", "Landroid/app/Application;", "Landroid/app/Activity;",
            "Landroid/app/Service;", "Landroid/view/ContextThemeWrapper;",
        )
        private val DEFAULT_ANCESTORS = setOf("Ljava/lang/Exception;", "Ljava/lang/RuntimeException;")
        private val ANCESTORS = mapOf(
            "Landroid/content/pm/PackageManager\$NameNotFoundException;" to
                setOf("Landroid/util/AndroidException;", "Ljava/lang/Exception;"),
            "Ljava/lang/ClassNotFoundException;" to setOf("Ljava/lang/ReflectiveOperationException;", "Ljava/lang/Exception;"),
            "Ljava/lang/NumberFormatException;" to
                setOf("Ljava/lang/IllegalArgumentException;", "Ljava/lang/RuntimeException;", "Ljava/lang/Exception;"),
            "Ljava/io/FileNotFoundException;" to setOf("Ljava/io/IOException;", "Ljava/lang/Exception;"),
        )

        fun width(type: String) = if (type == "J" || type == "D") 2 else 1

        fun simpleName(type: String) = type.substringAfterLast('/').removeSuffix(";")
    }
}
