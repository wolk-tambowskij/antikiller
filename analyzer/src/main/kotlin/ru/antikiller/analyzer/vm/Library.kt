package ru.antikiller.analyzer.vm

import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.SignalKind
import ru.antikiller.analyzer.apk.ComponentKind
import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.codes.ExtraKind
import ru.antikiller.analyzer.codes.SignalRules

/**
 * Упрощённые методы Java и Android. Здесь только то, что нужно для поиска кодов: строки, коллекции,
 * намерения, свойства системы, отражение. Всё остальное даёт [Unknown].
 */
internal class Library(private val machine: Machine) {

    private val program get() = machine.program
    private val trace get() = machine.trace
    private val followed = HashSet<String>()

    fun call(owner: String, name: String, returnType: String, args: List<Value>, types: List<String>): Value {
        if (savesData(owner, name)) trace.savesData()
        return launch(name, args)
            ?: basics(owner, name, args, types)
            ?: strings(owner, name, args)
            ?: system(owner, name, args)
            ?: intents(owner, name, args, types)
            ?: collections(owner, name, args)
            ?: reflection(owner, name, args)
            ?: files(owner, name, args)
            ?: tasks(owner, name, args)
            ?: otherwise(owner, returnType, args)
    }

    private fun savesData(owner: String, name: String) = when (owner) {
        "Landroid/content/SharedPreferences\$Editor;" -> name == "apply" || name == "commit"
        "Landroid/content/ContentResolver;" -> name in PROVIDER_CHANGES
        else -> false
    }

    /**
     * Неизменяемые коллекции Guava лежат внутри приложения и устроены как хэш-таблицы: по ним не видно, с чем
     * сравнивается код. Поэтому их создание подменяем обычными списками.
     */
    fun createImmutable(owner: String, name: String, args: List<Value>): Value? {
        if (!owner.startsWith(GUAVA_IMMUTABLE)) return null
        val kind = owner.removePrefix(GUAVA_IMMUTABLE)
        return when {
            kind == "Map;" && name == "of" -> Instance("Ljava/util/HashMap;", Pairs(args.chunked(2) { it[0] to it[1] }.toMutableList()))
            kind != "Set;" && kind != "List;" -> null
            name == "of" -> list(args.flatMap { (it as? ArrayValue)?.items?.toList() ?: listOf(it) })
            name == "copyOf" -> itemsOf(args.first())?.let(::list)
            else -> null
        }
    }

    fun staticField(owner: String, name: String, type: String): Value = when (owner) {
        "Landroid/os/Build;" -> fact(DeviceFact.Build(name))
        "Landroid/os/Build\$VERSION;" ->
            if (type == "I") IntValue(program.device.build("VERSION.$name")?.toIntOrNull() ?: DEFAULT_SDK)
            else fact(DeviceFact.Build("VERSION.$name"))
        "Ljava/lang/Boolean;" -> when (name) {
            "TRUE" -> box("Ljava/lang/Boolean;", ONE)
            "FALSE" -> box("Ljava/lang/Boolean;", ZERO)
            else -> Unknown(type)
        }
        "Ljava/io/File;" -> if (name.startsWith("separator")) Text("/") else Unknown(type)
        else -> Unknown(type)
    }

    // region Запуск экранов, служб и рассылок

    private fun launch(name: String, args: List<Value>): Value? {
        val kind = LAUNCHES[name] ?: return null
        val intent = args.firstNotNullOfOrNull { intentOf(it) }
        if (intent == null) {
            trace.launched(Launch(kind, null, null, null), null)
            return Unknown("Landroid/content/ComponentName;")
        }
        val action = textOf(intent.action)
        action?.let { SignalRules.ofString(it) }?.let { (signal, what) -> machine.signal(signal, what) }
        trace.launched(Launch(kind, intent.packageName, intent.className, action), intent.repeatable())
        follow(kind, intent, args)
        return Unknown("Landroid/content/ComponentName;")
    }

    /** Если код передан дальше внутрь того же приложения, сравнивают его уже там. */
    private fun follow(kind: ComponentKind, intent: IntentContent, args: List<Value>) {
        val target = intent.className ?: return
        if (intent.packageName != null && intent.packageName != program.manifest.packageName) return
        val dialed = intent.extras.values.any { dependsOnDialed(it) } || dependsOnDialed(intent.data)
        if (!dialed || !followed.add(target)) return
        val type = typeName(target)
        if (!machine.isFromApp(type)) return
        val carrier = args.first { intentOf(it) != null }
        when (kind) {
            ComponentKind.ACTIVITY -> trace.insideScreen {
                val activity = machine.create(type)
                (activity as? Instance)?.content = ActivityContent(carrier)
                machine.callByName(activity, "onCreate", ZERO)
            }
            ComponentKind.SERVICE -> {
                val service = machine.create(type)
                machine.callByName(service, "onStartCommand", carrier, ZERO, ONE)
                machine.callByName(service, "onHandleIntent", carrier)
                machine.callByName(service, "onHandleWork", carrier)
            }
            ComponentKind.RECEIVER ->
                machine.callByName(machine.create(type), "onReceive", Unknown(CONTEXT), carrier)
            ComponentKind.PROVIDER -> Unit
        }
    }

    private class ActivityContent(val intent: Value)

    private fun intentOf(value: Value) = (value as? Instance)?.content as? IntentContent

    // endregion

    // region Общие методы объектов

    private fun basics(owner: String, name: String, args: List<Value>, types: List<String>): Value? {
        val self = args.firstOrNull()
        when {
            name == "equals" && args.size == 2 -> return machine.equal(args[0], args[1])
            name == "hashCode" && args.size == 1 -> return hash(unwrap(args[0]))
            name == "getClass" && args.size == 1 -> return machine.typeOf(args[0])?.let { ClassValue(it) }
            name == "toString" && args.size == 1 -> return render(args[0])
            name == "name" && owner == "Ljava/lang/Enum;" -> return (self as? Instance)?.fields?.get(ENUM_NAME)
            name == "ordinal" && owner == "Ljava/lang/Enum;" -> return (self as? Instance)?.fields?.get(ENUM_ORDINAL)
            name == "valueOf" && owner == "Ljava/lang/Enum;" -> return enumConstant(args)
        }
        if (name == "<init>") return construct(owner, args, types)
        when (owner) {
            "Ljava/util/Objects;" -> return when (name) {
                "requireNonNull", "requireNonNullElse" -> self
                "isNull" -> machine.equal(args[0], ZERO)
                "nonNull" -> negate(machine.equal(args[0], ZERO))
                "hashCode" -> hash(unwrap(args[0]))
                else -> null
            }
            "Ljava/lang/Integer;", "Ljava/lang/Long;", "Ljava/lang/Short;", "Ljava/lang/Byte;" -> return numbers(owner, name, args)
            "Ljava/lang/Boolean;" -> return when (name) {
                "valueOf", "parseBoolean" -> {
                    val value = unwrap(args[0])
                    val parsed = if (value is Text) bool(value.value.equals("true", ignoreCase = true)) else value
                    if (name == "valueOf") box(owner, parsed) else parsed
                }
                "booleanValue" -> (self as? Instance)?.content as? Value
                "getBoolean" -> null
                else -> null
            }
            "Ljava/lang/Character;" -> return character(name, args)
            "Ljava/lang/Math;" -> return if (args.all { it is IntValue }) math(name, args.map { (it as IntValue).value }) else null
            "Ljava/lang/Class;" -> return null
        }
        return null
    }

    private fun hash(value: Value): Value? = when (value) {
        is Text -> if (value.origin is Origin.Fact) HashValue(value) else IntValue(value.value.hashCode())
        is Dialed -> HashValue(value)
        is IntValue -> value
        else -> null
    }

    private fun render(value: Value): Value? {
        val content = unwrap(value)
        return when {
            content is Text || content is Dialed -> content
            content is IntValue -> Text(content.value.toString())
            content is LongValue -> Text(content.value.toString())
            content is DialedNumber -> Dialed()
            value is Instance -> when (val inner = value.content) {
                is UriText -> inner.text
                is FilePath -> Text(inner.path)
                else -> null
            }
            else -> null
        }
    }

    private fun construct(owner: String, args: List<Value>, types: List<String>): Value? {
        val self = args[0] as? Instance ?: return ZERO
        val first = args.getOrNull(1)?.let(::unwrap)
        when (owner) {
            "Ljava/lang/String;" -> self.content = first as? Text ?: first as? Dialed ?: Text("")
            "Ljava/lang/StringBuilder;", "Ljava/lang/StringBuffer;" ->
                self.content = if (first is Text || first is Dialed) first else Text("")
            "Ljava/util/StringJoiner;" -> self.content = Unknown(Machine.STRING)
            "Ljava/lang/Enum;" -> {
                args.getOrNull(1)?.let { self.fields[ENUM_NAME] = it }
                args.getOrNull(2)?.let { self.fields[ENUM_ORDINAL] = it }
            }
            "Landroid/content/Intent;" -> self.content = newIntent(args.drop(1), types)
            "Landroid/os/Bundle;" -> self.content = Extras()
            "Landroid/content/ComponentName;" -> self.content = component(args.drop(1))
            "Ljava/io/File;" -> self.content = path(args.drop(1))?.let(::FilePath)
            "Ljava/io/InputStreamReader;", "Ljava/io/BufferedReader;", "Ljava/util/Scanner;", "Ljava/io/BufferedInputStream;" ->
                self.content = (args.getOrNull(1) as? Instance)?.content
            "Ljava/lang/Thread;" -> self.content = args.firstOrNull { it is Instance && it !== self && machine.isFromApp(it.type) }
            in COLLECTIONS -> self.content = Items(itemsOf(args.getOrNull(1))?.toMutableList() ?: ArrayList())
            in MAPS -> self.content = Pairs(ArrayList((args.getOrNull(1) as? Instance)?.let { it.content as? Pairs }?.entries.orEmpty()))
            else -> {
                collectCallbacks(owner, args.drop(1))
                return ZERO
            }
        }
        return ZERO
    }

    private fun enumConstant(args: List<Value>): Value? {
        val type = (args[0] as? ClassValue)?.type ?: return null
        val name = textOf(args[1]) ?: return null
        val values = program.dex.find(type)?.methods?.get("values()[$type")?.let { machine.invoke(it, emptyList()) } as? ArrayValue
        return values?.items?.firstOrNull { textOf((it as? Instance)?.fields?.get(ENUM_NAME) ?: ZERO) == name }
    }

    private fun numbers(owner: String, name: String, args: List<Value>): Value? {
        val value = unwrap(args.firstOrNull() ?: return null)
        return when (name) {
            "parseInt", "parseLong", "valueOf", "decode" -> {
                val number: Value = when {
                    value is Dialed -> if (value.prefix.isEmpty() && value.suffix.isEmpty()) DialedNumber else return null
                    value is Text -> {
                        val radix = args.getOrNull(1)?.let(::intOf) ?: 10
                        val parsed = value.value.toLongOrNull(radix)
                            ?: throw Thrown("Ljava/lang/NumberFormatException;", Instance("Ljava/lang/NumberFormatException;"))
                        if (owner == "Ljava/lang/Long;") LongValue(parsed) else IntValue(parsed.toInt(), value.origin)
                    }
                    value is IntValue || value is LongValue || value is DialedNumber -> value
                    else -> return null
                }
                if (name == "valueOf" || name == "decode") box(owner, number) else number
            }
            "intValue", "longValue", "shortValue", "byteValue" -> when {
                name == "longValue" && value is IntValue -> LongValue(value.value.toLong())
                name == "intValue" && value is LongValue -> IntValue(value.value.toInt())
                else -> value.takeIf { it is IntValue || it is LongValue || it is DialedNumber }
            }
            "toString" -> render(value)
            "compare" -> if (args.all { it is IntValue }) IntValue((args[0] as IntValue).value.compareTo((args[1] as IntValue).value)) else null
            else -> null
        }
    }

    private fun character(name: String, args: List<Value>): Value? {
        val char = (args.firstOrNull()?.let(::unwrap) as? IntValue)?.value?.toChar() ?: return null
        return when (name) {
            "isDigit" -> bool(char.isDigit())
            "isLetter" -> bool(char.isLetter())
            "isWhitespace" -> bool(char.isWhitespace())
            "valueOf" -> box("Ljava/lang/Character;", args[0])
            "charValue" -> unwrap(args[0])
            "toString" -> Text(char.toString())
            else -> null
        }
    }

    private fun math(name: String, args: List<Int>): Value? = when (name) {
        "max" -> IntValue(maxOf(args[0], args[1]))
        "min" -> IntValue(minOf(args[0], args[1]))
        "abs" -> IntValue(kotlin.math.abs(args[0]))
        else -> null
    }

    private fun negate(value: Value): Value = if (value is IntValue) bool(value.value == 0) else value

    private fun box(type: String, value: Value): Value = Instance(type, value)

    // endregion

    // region Строки

    private fun strings(owner: String, name: String, args: List<Value>): Value? {
        when (owner) {
            "Landroid/text/TextUtils;" -> return when (name) {
                "equals" -> machine.equal(args[0], args[1])
                "isEmpty" -> if (isNull(args[0])) ONE else textCall(unwrap(args[0]), "isEmpty", args.drop(1))
                "isDigitsOnly" -> when (val text = unwrap(args[0])) {
                    is Dialed -> ONE
                    is Text -> bool(text.value.all { it.isDigit() })
                    else -> null
                }
                else -> null
            }
            // Набранный номер очищают от пробелов и скобок; в кодах их нет.
            "Landroid/telephony/PhoneNumberUtils;" -> if (name in NUMBER_CLEANERS) {
                return unwrap(args[0]).takeIf { it is Text || it is Dialed }
            }
            "Ljava/lang/StringBuilder;", "Ljava/lang/StringBuffer;" -> return builder(name, args)
            "Ljava/lang/String;" -> if (name == "valueOf" || name == "copyValueOf") return render(args[0]) ?: if (isNull(args[0])) Text("null") else null
        }
        if (owner != "Ljava/lang/String;" && owner != "Ljava/lang/CharSequence;" && owner != "Ljava/lang/Comparable;") return null
        val self = unwrap(args.firstOrNull() ?: return null)
        return textCall(self, name, args.drop(1))
    }

    private fun builder(name: String, args: List<Value>): Value? {
        val self = args[0] as? Instance ?: return null
        return when (name) {
            "append" -> {
                val added = args.getOrNull(1)?.let { render(it) ?: if (isNull(it)) Text("null") else it } ?: return self
                self.content = join(self.content as? Value ?: Text(""), added)
                self
            }
            "toString", "substring" -> if (args.size == 1) self.content as? Value else null
            "length" -> (self.content as? Text)?.let { IntValue(it.value.length) }
            "setLength" -> {
                self.content = Text("")
                ZERO
            }
            else -> null
        }
    }

    private fun join(left: Value, right: Value): Value = when {
        left is Text && right is Text -> when {
            left.value.isEmpty() -> right
            right.value.isEmpty() -> left
            else -> Text(left.value + right.value, listOf(left.origin, right.origin).firstOrNull { it == Origin.Dialed })
        }
        left is Dialed && right is Text -> Dialed(left.prefix, left.suffix + right.value)
        left is Text && right is Dialed -> Dialed(left.value + right.prefix, right.suffix)
        else -> Unknown(Machine.STRING, dependsOnDialed(left) || dependsOnDialed(right))
    }

    private fun textCall(self: Value, name: String, args: List<Value>): Value? = when (self) {
        is Text -> knownText(self, name, args)
        is Dialed -> dialedText(self, name, args)
        else -> null
    }

    private fun knownText(self: Text, name: String, args: List<Value>): Value? {
        val text = self.value
        val other = args.firstOrNull()?.let(::unwrap)
        val otherText = (other as? Text)?.value
        // Строка из программы проверяется на вхождение набранного кода: "8802,114".contains(code).
        if (other is Dialed && name in setOf("contains", "indexOf", "startsWith", "endsWith", "matches")) {
            for (part in NUMBER.findAll(text)) machine.matchDialed(other, other.prefix + part.value + other.suffix)
            return if (name == "indexOf") IntValue(-1) else ZERO
        }
        fun check(outcome: Boolean, flip: String?): Value {
            val opposite = if (outcome) Machine.OTHER else flip ?: Machine.OTHER
            machine.dependsOn(self.origin, outcome, "$name:$otherText", opposite)
            return bool(outcome)
        }
        fun same(value: String) = Text(value, self.origin)
        return when (name) {
            "length" -> IntValue(text.length)
            "isEmpty", "isBlank" -> {
                machine.dependsOn(self.origin, text.isEmpty(), name, if (text.isEmpty()) Machine.OTHER else "")
                bool(if (name == "isEmpty") text.isEmpty() else text.isBlank())
            }
            "trim", "strip" -> same(text.trim())
            "intern", "toString", "subSequence" -> if (args.isEmpty()) self else null
            "toLowerCase" -> same(text.lowercase())
            "toUpperCase" -> same(text.uppercase())
            "equalsIgnoreCase", "contentEquals" -> when {
                other is Dialed -> machine.matchDialed(other, text)
                otherText == null -> if (other != null && isNull(other)) ZERO else null
                self.origin !is Origin.Fact -> {
                    val outcome = text.equals(otherText, ignoreCase = true)
                    machine.dependsOn((other as Text).origin, outcome, "$name:$text", if (outcome) Machine.OTHER else text)
                    bool(outcome)
                }
                else -> check(text.equals(otherText, ignoreCase = true), otherText)
            }
            "compareTo" -> otherText?.let { IntValue(text.compareTo(it)) }
            "contains" -> otherText?.let { check(it in text, it) }
            "startsWith" -> otherText?.let { check(text.startsWith(it, intOf(args.getOrNull(1) ?: ZERO) ?: 0), it) }
            "endsWith" -> otherText?.let { check(text.endsWith(it), it) }
            "matches" -> otherText?.let { bool(Regex(it).matches(text)) }
            "indexOf", "lastIndexOf" -> {
                val needle = otherText ?: (other as? IntValue)?.value?.toChar()?.toString() ?: return null
                IntValue(if (name == "indexOf") text.indexOf(needle) else text.lastIndexOf(needle))
            }
            "charAt" -> intOf(args[0])?.let { text.getOrNull(it) }?.let { IntValue(it.code) }
            "substring" -> {
                val from = intOf(args[0]) ?: return null
                val to = args.getOrNull(1)?.let { intOf(it) ?: return null } ?: text.length
                same(text.substring(from, to))
            }
            "replace", "replaceAll", "replaceFirst" -> {
                val target = render(args[0])?.let(::textOf) ?: return null
                val replacement = render(args[1])?.let(::textOf) ?: return null
                same(
                    when (name) {
                        "replace" -> text.replace(target, replacement)
                        "replaceAll" -> text.replace(Regex(target), replacement)
                        else -> text.replaceFirst(Regex(target), replacement)
                    },
                )
            }
            "split" -> otherText?.let { pattern ->
                val parts = text.split(Regex(pattern)).dropLastWhile { it.isEmpty() }
                ArrayValue("[${Machine.STRING}", Array(parts.size) { same(parts[it]) })
            }
            "concat" -> other?.let { join(self, it) }
            "toCharArray" -> ArrayValue("[C", Array(text.length) { IntValue(text[it].code) })
            "hashCode" -> hash(self)
            else -> null
        }
    }

    private fun dialedText(self: Dialed, name: String, args: List<Value>): Value? {
        val other = args.firstOrNull()?.let(::unwrap)
        val otherText = (other as? Text)?.value
        return when (name) {
            "trim", "strip", "intern", "toString", "toLowerCase", "toUpperCase" -> self
            "isEmpty", "isBlank" -> ZERO
            "equalsIgnoreCase", "contentEquals" -> if (otherText != null) machine.matchDialed(self, otherText) else null
            "contains" -> when {
                otherText == null -> null
                otherText in self.prefix || otherText in self.suffix -> ONE
                else -> {
                    val code = otherText.removePrefix(self.prefix).removeSuffix(self.suffix)
                    machine.found(code)
                    ZERO
                }
            }
            "startsWith" -> when {
                otherText == null -> null
                self.prefix.startsWith(otherText) -> ONE
                else -> null
            }
            "endsWith" -> when {
                otherText == null -> null
                self.suffix.isNotEmpty() && self.suffix.endsWith(otherText) -> ONE
                else -> {
                    otherText.removePrefix("/").removeSuffix(self.suffix).let(machine::found)
                    ZERO
                }
            }
            "substring" -> {
                val from = intOf(args[0]) ?: return null
                if (args.size == 1 && from <= self.prefix.length) Dialed(self.prefix.substring(from), self.suffix) else null
            }
            "replace" -> {
                val replacement = args.getOrNull(1)?.let(::textOf)
                if (otherText == null || replacement == null) null
                else Dialed(self.prefix.replace(otherText, replacement), self.suffix.replace(otherText, replacement))
            }
            "split" -> {
                if (otherText == null) return null
                val parts = self.prefix.split(Regex(otherText)).filter { it.isNotEmpty() }.map { Text(it) as Value }
                ArrayValue("[${Machine.STRING}", (parts + Dialed("", self.suffix)).toTypedArray())
            }
            "hashCode" -> HashValue(self)
            else -> null
        }
    }

    // endregion

    // region Система

    private fun fact(fact: DeviceFact): Value = Text(machine.world.value(program.device, fact) ?: "unknown", Origin.Fact(fact))

    private fun property(name: String): String? =
        machine.world.value(program.device, DeviceFact.Property(name))?.takeIf { it.isNotEmpty() }

    private fun system(owner: String, name: String, args: List<Value>): Value? {
        if (name == "getPackageName" && args.size == 1) return Text(program.manifest.packageName)
        when (owner) {
            "Landroid/os/SystemProperties;" -> {
                val key = textOf(args[0]) ?: return null
                val origin = Origin.Fact(DeviceFact.Property(key))
                val value = property(key)
                return when (name) {
                    "get" -> when {
                        value != null -> Text(value, origin)
                        args.size == 1 || isNull(args[1]) -> Text("", origin)
                        else -> textOf(args[1])?.let { Text(it, origin) }
                    }
                    "getBoolean" -> when (value) {
                        "1", "y", "yes", "true", "on" -> IntValue(1, origin)
                        "0", "n", "no", "false", "off" -> IntValue(0, origin)
                        else -> IntValue(intOf(args[1]) ?: 0, origin)
                    }
                    "getInt" -> IntValue(value?.toIntOrNull() ?: intOf(args[1]) ?: 0, origin)
                    "getLong" -> value?.toLongOrNull()?.let(::LongValue) ?: args[1]
                    else -> ZERO
                }
            }
            "Landroid/content/pm/PackageManager;" -> return packages(name, args)
            "Landroid/content/res/Resources;", "Landroid/content/Context;", "Landroid/content/ContextWrapper;",
            "Landroid/app/Activity;", "Landroid/app/Service;", "Landroid/app/Application;" -> resources(name, args)?.let { return it }
            "Landroid/widget/Toast;" -> if (name == "makeText") message(args.getOrNull(1))
            "Landroid/app/ActivityManager;" -> if (name == "isUserAMonkey") return ZERO
            "Landroid/os/UserManager;" -> if (name in setOf("isUserUnlocked", "isSystemUser", "isPrimaryUser", "isAdminUser")) return ONE
            "Landroid/os/UserHandle;" -> if (name == "myUserId" || name == "getCallingUserId") return ZERO
            "Landroid/app/ActivityThread;" -> if (name.startsWith("current")) return Unknown(CONTEXT)
            "Landroid/util/Log;", "Landroid/util/Slog;" -> return ZERO
        }
        return null
    }

    private fun packages(name: String, args: List<Value>): Value? {
        val packageName = args.getOrNull(1)?.let(::textOf)
        if (packageName != null && name in PACKAGE_LOOKUPS) {
            val installed = isInstalled(packageName)
            if (!installed) {
                if (name == "getLaunchIntentForPackage") return ZERO
                throw Thrown(NAME_NOT_FOUND, Instance(NAME_NOT_FOUND))
            }
            return null
        }
        val intent = args.getOrNull(1)?.let(::intentOf)
        if (name == "resolveActivity" && intent?.packageName != null && intent.packageName != program.manifest.packageName) {
            return if (isInstalled(intent.packageName!!)) null else ZERO
        }
        return null
    }

    private fun isInstalled(packageName: String): Boolean {
        val fact = DeviceFact.Installed(packageName)
        val installed = packageName == program.manifest.packageName || machine.world.value(program.device, fact) == "true"
        machine.factOutcome(fact, installed, (!installed).toString())
        return installed
    }

    private fun resources(name: String, args: List<Value>): Value? {
        val id = args.getOrNull(1)?.let(::intOf)
        return when (name) {
            "getStringArray", "getTextArray" -> id?.let(program.resources::stringArray)
                ?.let { list -> ArrayValue("[${Machine.STRING}", Array(list.size) { Text(list[it]) }) }
            "getString", "getText" -> id?.let { program.resources.string(it, "en") }?.let { Text(it) }
            "getIntent" -> ((args[0] as? Instance)?.content as? ActivityContent)?.intent
            "getApplicationContext", "getBaseContext" -> if (isNull(args[0])) null else args[0]
            else -> null
        }
    }

    private fun message(value: Value?) {
        if (value == null) return
        val text = textOf(value)?.let { Localized(it) } ?: intOf(value)?.let(program.resources::localized) ?: return
        trace.messages += text
    }

    // endregion

    // region Намерения и адреса

    private fun newIntent(args: List<Value>, types: List<String>): IntentContent {
        val content = IntentContent()
        for ((index, arg) in args.withIndex()) {
            val value = unwrap(arg)
            when {
                value is ClassValue -> {
                    content.className = className(value.type)
                    content.packageName = program.manifest.packageName
                }
                value is Text && isNull(content.action) -> content.action = value
                arg is Instance && arg.content is UriText -> content.data = arg
                arg is Instance && arg.content is IntentContent -> {
                    val source = arg.content as IntentContent
                    content.action = source.action
                    content.data = source.data
                    content.packageName = source.packageName
                    content.className = source.className
                    content.extras.include(source.extras)
                    content.flags = source.flags
                    content.categories += source.categories
                    content.isExact = source.isExact
                }
                // Контекст на намерение не влияет, а любой другой неизвестный аргумент делает его неточным.
                !isNull(arg) && types.getOrNull(index) != CONTEXT -> content.isExact = false
            }
        }
        return content
    }

    private fun component(args: List<Value>): ComponentContent {
        val first = args.firstOrNull()?.let(::unwrap)
        val packageName = (first as? Text)?.value ?: program.manifest.packageName
        val className = when (val second = args.getOrNull(1)?.let(::unwrap)) {
            is Text -> if (second.value.startsWith(".")) packageName + second.value else second.value
            is ClassValue -> className(second.type)
            else -> null
        }
        return ComponentContent(packageName, className)
    }

    private fun intents(owner: String, name: String, args: List<Value>, types: List<String>): Value? {
        val self = args.firstOrNull()
        val content = (self as? Instance)?.content
        when (owner) {
            "Landroid/net/Uri;" -> return uri(name, args)
            "Landroid/content/ComponentName;" -> if (content is ComponentContent) return when (name) {
                "getPackageName" -> content.packageName?.let { Text(it) }
                "getClassName" -> content.className?.let { Text(it) }
                else -> null
            }
            "Landroid/os/BaseBundle;", "Landroid/os/Bundle;" -> if (content is Extras) return extras(self, content, name, args, types)
            "Landroid/content/Intent;" -> if (content is IntentContent) return intent(self, content, name, args, types)
        }
        return null
    }

    private fun intent(self: Instance, content: IntentContent, name: String, args: List<Value>, types: List<String>): Value? {
        when (name) {
            "getAction" -> return content.action
            "getData" -> return content.data
            "getDataString" -> return ((content.data as? Instance)?.content as? UriText)?.text ?: ZERO
            "getScheme" -> return ((content.data as? Instance)?.content as? UriText)?.let { uriPart(it.text, "getScheme") }
            "getExtras" -> return Instance("Landroid/os/Bundle;", content.extras)
            "getPackage" -> return content.packageName?.let { Text(it) } ?: ZERO
            "getComponent" -> return content.className?.let {
                Instance("Landroid/content/ComponentName;", ComponentContent(content.packageName, it))
            } ?: ZERO
            "setAction" -> content.action = args[1]
            "setData", "setDataAndNormalize" -> content.data = args[1]
            "setDataAndType" -> {
                content.data = args[1]
                content.isExact = false
            }
            "setPackage" -> {
                content.packageName = textOf(args[1])
                if (content.packageName == null && !isNull(args[1])) content.isExact = false
            }
            "setClass", "setClassName", "setComponent" -> {
                val component = (args[1] as? Instance)?.content as? ComponentContent ?: component(args.drop(1))
                content.packageName = component.packageName
                content.className = component.className
                if (component.className == null) content.isExact = false
            }
            "setFlags", "addFlags" -> {
                val flags = intOf(args[1])
                if (flags == null) content.isExact = false
                else content.flags = if (name == "addFlags") content.flags or flags else flags
            }
            "addCategory" -> textOf(args[1])?.let { content.categories += it } ?: run { content.isExact = false }
            "putExtras" -> ((args[1] as? Instance)?.content as? Extras)?.let(content.extras::include) ?: run { content.isExact = false }
            else -> {
                extras(self, content.extras, name, args, types)?.let { return it }
                if (!INTENT_CHANGES.containsMatchIn(name)) return null
                content.isExact = false
            }
        }
        return self
    }

    private fun extras(self: Instance, extras: Extras, name: String, args: List<Value>, types: List<String>): Value? {
        val key = args.getOrNull(1)?.let(::textOf)
        val isPut = name.startsWith("put")
        if (isPut && (key == null || args.size != 3) || name == "clear" || name.startsWith("remove")) extras.isExact = false
        return when {
            key == null -> null
            isPut -> {
                extras[key] = args[2]
                extras.kinds[key] = extraKind(name, types)
                self
            }
            name == "hasExtra" || name == "containsKey" -> bool(key in extras)
            name.startsWith("get") -> extras[key] ?: args.getOrNull(2) ?: ZERO
            else -> null
        }
    }

    private fun extraKind(name: String, types: List<String>): ExtraKind? = when (name) {
        "putExtra" -> when (types.getOrNull(1)) {
            Machine.STRING, "Ljava/lang/CharSequence;" -> ExtraKind.TEXT
            "I" -> ExtraKind.INT
            "J" -> ExtraKind.LONG
            "Z" -> ExtraKind.BOOLEAN
            else -> null
        }
        "putString", "putCharSequence" -> ExtraKind.TEXT
        "putInt" -> ExtraKind.INT
        "putLong" -> ExtraKind.LONG
        "putBoolean" -> ExtraKind.BOOLEAN
        else -> null
    }

    private fun uri(name: String, args: List<Value>): Value? {
        if (name == "parse") return newUri(unwrap(args[0]))
        if (name == "fromParts") {
            val scheme = textOf(args[0]) ?: return null
            return newUri(join(Text("$scheme:"), unwrap(args[1])))
        }
        val text = ((args.firstOrNull() as? Instance)?.content as? UriText)?.text ?: return null
        return uriPart(text, name)
    }

    fun newUri(text: Value): Value = Instance("Landroid/net/Uri;", UriText(text))

    private fun uriPart(text: Value, name: String): Value? {
        val origin = (text as? Text)?.origin
        val full = when (text) {
            is Text -> text.value
            is Dialed -> text.prefix
            else -> return null
        }
        val scheme = full.substringBefore(':', "")
        val rest = full.substringAfter(':')
        fun cut(prefixLength: Int): Value =
            if (text is Dialed) Dialed(text.prefix.drop(prefixLength), text.suffix) else Text(full.drop(prefixLength), origin)
        return when (name) {
            "getScheme" -> Text(scheme)
            "getHost", "getAuthority", "getEncodedAuthority" -> {
                if (!rest.startsWith("//")) return ZERO
                if (text is Dialed) Dialed(text.prefix.substringAfter("//"), text.suffix.substringBefore('/'))
                else Text(rest.removePrefix("//").substringBefore('/').substringBefore('?'), origin)
            }
            "getSchemeSpecificPart", "getEncodedSchemeSpecificPart" -> cut(scheme.length + 1)
            "toString" -> text
            "getPath", "getEncodedPath" -> if (text is Dialed) Text("") else Text(rest.removePrefix("//").substringAfter('/', "").let { if (it.isEmpty()) "" else "/$it" })
            "getLastPathSegment", "getQuery", "getFragment" -> ZERO
            else -> null
        }
    }

    // endregion

    // region Коллекции и потоки

    private fun itemsOf(value: Value?): List<Value>? = when (value) {
        is ArrayValue -> value.items.toList()
        is Instance -> when (val content = value.content) {
            is Items -> content.list
            else -> null
        }
        else -> null
    }

    private fun list(items: List<Value>, type: String = "Ljava/util/ArrayList;") = Instance(type, Items(items.toMutableList()))

    private fun contains(items: List<Value>, wanted: Value): Value {
        var unknown: Value? = null
        for (item in items) {
            val same = machine.equal(item, wanted)
            if (same is Unknown) unknown = same else if (machine.isTrue(same)) return ONE
        }
        return unknown ?: ZERO
    }

    private fun collections(owner: String, name: String, args: List<Value>): Value? {
        when (owner) {
            "Ljava/util/Arrays;" -> return when (name) {
                "asList", "stream" -> itemsOf(args[0])?.let(::list)
                "copyOf" -> args[0]
                "sort", "fill" -> ZERO
                "equals" -> null
                "binarySearch" -> null
                else -> null
            }
            "Ljava/util/Collections;" -> return when (name) {
                "singletonList", "singleton" -> list(args)
                "emptyList", "emptySet" -> list(emptyList())
                "emptyMap" -> Instance("Ljava/util/HashMap;", Pairs())
                "singletonMap" -> Instance("Ljava/util/HashMap;", Pairs(mutableListOf(args[0] to args[1])))
                "addAll" -> {
                    ((args[0] as? Instance)?.content as? Items)?.list?.addAll(itemsOf(args[1]).orEmpty())
                    ONE
                }
                else -> if (name.startsWith("unmodifiable") || name.startsWith("synchronized")) args[0] else null
            }
            "Ljava/util/stream/Stream;", "Ljava/util/stream/IntStream;" -> when (name) {
                "of" -> return list(itemsOf(args.firstOrNull()) ?: args)
                "empty" -> return list(emptyList())
                "range", "rangeClosed" -> {
                    val from = intOf(args[0]) ?: return null
                    val to = (intOf(args[1]) ?: return null) + if (name == "rangeClosed") 1 else 0
                    return if (to - from in 0..MAX_RANGE) list((from until to).map { IntValue(it) }) else null
                }
            }
            "Ljava/util/List;", "Ljava/util/Set;" -> if (name == "of" || name == "copyOf") {
                return list(if (args.size == 1) itemsOf(args[0]) ?: args else args)
            }
            "Ljava/util/Map;" -> when (name) {
                "of" -> return Instance("Ljava/util/HashMap;", Pairs(args.chunked(2) { it[0] to it[1] }.toMutableList()))
                "entry" -> return entry(args[0] to args[1])
                "ofEntries" -> return Instance(
                    "Ljava/util/HashMap;",
                    Pairs(itemsOf(args[0]).orEmpty().mapNotNull { pairOf(it) }.toMutableList()),
                )
            }
            "Ljava/util/Optional;" -> when (name) {
                "of", "ofNullable" -> return Instance(owner, OptionalContent(args[0].takeIf { !isNull(it) }))
                "empty" -> return Instance(owner, OptionalContent(null))
            }
        }
        val self = args.firstOrNull() as? Instance ?: return null
        return when (val content = self.content) {
            is Items -> items(self, content, name, args.drop(1))
            is Pairs -> pairs(content, name, args.drop(1))
            is OptionalContent -> optional(self, content, name, args.drop(1))
            is Pair<*, *> -> when (name) {
                "getKey" -> content.first as Value
                "getValue" -> content.second as Value
                else -> null
            }
            else -> null
        }
    }

    private fun entry(pair: Pair<Value, Value>) = Instance("Ljava/util/Map\$Entry;", pair)

    @Suppress("UNCHECKED_CAST")
    private fun pairOf(value: Value) = (value as? Instance)?.content as? Pair<Value, Value>

    private fun test(predicate: Value, item: Value): Boolean = machine.isTrue(apply(predicate, "test", item) ?: Unknown("Z"))

    private fun apply(function: Value, name: String, vararg args: Value): Value? = machine.callByName(function, name, *args)

    private fun items(self: Instance, content: Items, name: String, args: List<Value>): Value? {
        val items = content.list
        return when (name) {
            "add", "addLast", "offer", "push" -> {
                if (args.size == 2) items.add((intOf(args[0]) ?: 0).coerceIn(0, items.size), args[1])
                else if ("Set;" !in self.type || !machine.isTrue(contains(items, args[0]))) items.add(args[0])
                ONE
            }
            "addAll" -> {
                items.addAll(itemsOf(args.last()).orEmpty())
                ONE
            }
            "clear" -> {
                items.clear()
                ZERO
            }
            "size", "count" -> if (name == "size") IntValue(items.size) else LongValue(items.size.toLong())
            "isEmpty" -> bool(items.isEmpty())
            "get", "elementAt" -> intOf(args[0])?.let { items.getOrNull(it) }
            "getFirst" -> items.firstOrNull()
            "getLast" -> items.lastOrNull()
            "contains" -> contains(items, args[0])
            "indexOf" -> items.indexOfFirst { machine.isTrue(machine.equal(it, args[0])) }.let { IntValue(it) }
            "containsAll" -> null
            "iterator", "listIterator", "spliterator" -> Instance("Ljava/util/Iterator;", Items(ArrayList(items)))
            "hasNext" -> bool(content.position < items.size)
            "next" -> items.getOrNull(content.position++)
            "stream", "parallelStream", "sorted", "distinct", "boxed", "sequential", "parallel", "peek" -> list(items)
            "toArray" -> ArrayValue("[${DexClasses.OBJECT}", items.toTypedArray())
            "toList", "collect" -> list(items)
            "filter" -> list(items.filter { test(args[0], it) })
            "map", "mapToObj" -> list(items.map { apply(args[0], "apply", it) ?: Unknown(DexClasses.OBJECT, dependsOnDialed(it)) })
            "anyMatch" -> bool(items.any { test(args[0], it) })
            "allMatch" -> bool(items.all { test(args[0], it) })
            "noneMatch" -> bool(items.none { test(args[0], it) })
            "findFirst", "findAny" -> Instance("Ljava/util/Optional;", OptionalContent(items.firstOrNull()))
            "forEach", "forEachOrdered" -> {
                items.toList().forEach { apply(args[0], "accept", it) }
                ZERO
            }
            else -> null
        }
    }

    private fun pairs(content: Pairs, name: String, args: List<Value>): Value? {
        val entries = content.entries
        fun find(key: Value) = entries.firstOrNull { machine.isTrue(machine.equal(it.first, key)) }
        return when (name) {
            "put", "putIfAbsent", "append" -> {
                val old = if (args[0] is Dialed) null else entries.firstOrNull { textOf(it.first) != null && textOf(it.first) == textOf(args[0]) }
                if (old != null) entries.remove(old)
                entries += args[0] to args[1]
                old?.second ?: ZERO
            }
            "get", "getOrDefault" -> find(args[0])?.second ?: args.getOrNull(1) ?: ZERO
            "containsKey" -> bool(find(args[0]) != null)
            "containsValue" -> contains(entries.map { it.second }, args[0])
            "size" -> IntValue(entries.size)
            "isEmpty" -> bool(entries.isEmpty())
            "keySet" -> list(entries.map { it.first })
            "values" -> list(entries.map { it.second })
            "entrySet" -> list(entries.map(::entry))
            "forEach" -> {
                entries.toList().forEach { apply(args[0], "accept", it.first, it.second) }
                ZERO
            }
            else -> null
        }
    }

    private fun optional(self: Instance, content: OptionalContent, name: String, args: List<Value>): Value? {
        val value = content.value
        return when (name) {
            "isPresent" -> bool(value != null)
            "isEmpty" -> bool(value == null)
            "get", "orElseThrow" -> value
            "orElse" -> value ?: args[0]
            "orElseGet" -> value ?: apply(args[0], "get")
            "map" -> if (value == null) self else {
                val mapped = apply(args[0], "apply", value)
                Instance(self.type, OptionalContent(mapped?.takeIf { !isNull(it) }))
            }
            "flatMap" -> if (value == null) self else apply(args[0], "apply", value)
            "filter" -> if (value == null || test(args[0], value)) self else Instance(self.type, OptionalContent(null))
            "ifPresent" -> {
                if (value != null) apply(args[0], "accept", value)
                ZERO
            }
            "ifPresentOrElse" -> {
                if (value != null) apply(args[0], "accept", value) else apply(args[1], "run")
                ZERO
            }
            else -> null
        }
    }

    // endregion

    // region Отражение

    private fun reflection(owner: String, name: String, args: List<Value>): Value? {
        when (owner) {
            "Ljava/lang/Class;" -> {
                if (name == "forName") {
                    val wanted = textOf(args[0]) ?: return null
                    val type = typeName(wanted)
                    if (machine.isFromApp(type) || SYSTEM_PREFIXES.any(wanted::startsWith)) return ClassValue(type)
                    throw Thrown("Ljava/lang/ClassNotFoundException;", Instance("Ljava/lang/ClassNotFoundException;"))
                }
                val self = args[0] as? ClassValue ?: return null
                return when (name) {
                    "getName", "getCanonicalName", "getTypeName" -> Text(className(self.type))
                    "getSimpleName" -> Text(className(self.type).substringAfterLast('.').substringAfterLast('$'))
                    "newInstance" -> machine.create(self.type)
                    "getConstructor", "getDeclaredConstructor" -> Instance("Ljava/lang/reflect/Constructor;", MethodContent(self.type, "<init>"))
                    "getMethod", "getDeclaredMethod" ->
                        textOf(args[1])?.let { Instance("Ljava/lang/reflect/Method;", MethodContent(self.type, it)) }
                    "isInstance" -> machine.typeOf(args[1])?.let { bool(program.dex.isSubtype(it, self.type)) }
                    "getClassLoader" -> Unknown("Ljava/lang/ClassLoader;")
                    else -> null
                }
            }
            "Ljava/lang/ClassLoader;" -> if (name == "loadClass") return reflection("Ljava/lang/Class;", "forName", args.drop(1))
            "Ljava/util/ServiceLoader;" -> if (name == "load") {
                val type = args.firstNotNullOfOrNull { it as? ClassValue }?.type ?: return null
                val providers = program.apk.read("META-INF/services/${className(type)}")?.decodeToString().orEmpty()
                return list(classLines(providers).map { machine.create(it) })
            }
        }
        val method = (args.firstOrNull() as? Instance)?.content as? MethodContent ?: return null
        return when (name) {
            "newInstance" -> machine.create(method.type, *itemsOf(args.getOrNull(1)).orEmpty().toTypedArray())
            "invoke" -> {
                val arguments = itemsOf(args.getOrNull(2)).orEmpty()
                val definition = program.dex.find(method.type)?.methods?.values
                    ?.firstOrNull { it.name == method.name && it.parameterTypes.size == arguments.size && it.hasCode }
                when {
                    definition == null -> {
                        val receiver = if (isNull(args[1])) emptyList() else listOf(args[1])
                        program.rules.ofCall(method.type, method.name) { arguments.mapNotNull(::textOf) }
                            ?.let { (kind, what) -> machine.signal(kind, what) }
                        machine.library(method.type, method.name, DexClasses.OBJECT, receiver + arguments)
                    }
                    definition.isStatic -> machine.invoke(definition, arguments)
                    else -> machine.callByName(args[1], method.name, *arguments.toTypedArray())
                }
            }
            "setAccessible" -> ZERO
            else -> null
        }
    }

    /** Имена классов приложения, перечисленные в тексте по одному на строке. */
    private fun classLines(text: String): List<String> =
        text.lines().map { typeName(it.substringBefore('#').trim()) }.filter(machine::isFromApp)

    // endregion

    // region Файлы

    private fun path(args: List<Value>): String? {
        val parts = args.map { textOf(it) ?: ((it as? Instance)?.content as? FilePath)?.path ?: return null }
        return parts.joinToString("/")
    }

    private fun files(owner: String, name: String, args: List<Value>): Value? {
        if (owner == "Landroid/content/res/AssetManager;" && name == "open") {
            val asset = textOf(args[1]) ?: return null
            val bytes = program.apk.read("assets/$asset")
                ?: throw Thrown("Ljava/io/FileNotFoundException;", Instance("Ljava/io/FileNotFoundException;"))
            return Instance("Ljava/io/InputStream;", Lines(if (bytes.size > MAX_ASSET) emptyList() else bytes.decodeToString().lines()))
        }
        if (owner == "Ljava/nio/file/Paths;" && name == "get" || owner == "Ljava/nio/file/Path;" && name == "of") {
            return Instance("Ljava/nio/file/Path;", textOf(args[0])?.let(::FilePath))
        }
        val self = args.firstOrNull() as? Instance ?: return null
        return when (val content = self.content) {
            is Lines -> when (name) {
                "readLine" -> content.lines.getOrNull(content.position++)?.let { Text(it) } ?: ZERO
                "nextLine", "next" -> Text(content.lines.getOrElse(content.position++) { "" })
                "hasNextLine", "hasNext", "ready" -> bool(content.position < content.lines.size)
                "lines" -> list(content.lines.map { Text(it) })
                "close" -> ZERO
                else -> null
            }
            is FilePath -> when (name) {
                "getPath", "getAbsolutePath", "getCanonicalPath" -> Text(content.path)
                "getName" -> Text(content.path.substringAfterLast('/'))
                else -> null
            }
            else -> null
        }
    }

    // endregion

    // region Фоновые задачи: выполняем сразу

    private fun tasks(owner: String, name: String, args: List<Value>): Value? {
        val self = args.firstOrNull() ?: return null
        when (name) {
            "start" -> if (owner == "Ljava/lang/Thread;") {
                val body = ((self as? Instance)?.content as? Value) ?: self
                machine.callByName(body, "run")
                return ZERO
            }
            "post", "postDelayed", "postAtFrontOfQueue", "execute", "submit", "schedule", "runOnUiThread", "runAsync" -> {
                if (owner == "Landroid/os/AsyncTask;") {
                    val input = args.getOrNull(1) ?: ZERO
                    val result = machine.callByName(self, "doInBackground", input) ?: ZERO
                    machine.callByName(self, "onPostExecute", result)
                    return self
                }
                val job = args.drop(1).ifEmpty { args }.firstOrNull { it is Instance && machine.isFromApp(it.type) } ?: return null
                return machine.callByName(job, "run") ?: machine.callByName(job, "call") ?: ZERO
            }
            "obtain", "obtainMessage" -> {
                val message = Instance("Landroid/os/Message;")
                val numbers = args.filter { it is IntValue }
                numbers.firstOrNull()?.let { message.fields["what:I"] = it }
                args.lastOrNull { it !is IntValue && it !== self }?.let { message.fields["obj:Ljava/lang/Object;"] = it }
                message.content = if (self is Instance && machine.isFromApp(self.type)) TargetContent(self) else null
                return message
            }
            "sendMessage", "sendMessageDelayed", "sendMessageAtFrontOfQueue" -> {
                machine.callByName(self, "handleMessage", args[1])
                return ONE
            }
            "sendEmptyMessage", "sendEmptyMessageDelayed" -> {
                val message = Instance("Landroid/os/Message;")
                message.fields["what:I"] = args[1]
                machine.callByName(self, "handleMessage", message)
                return ONE
            }
            "sendToTarget" -> {
                val target = ((self as? Instance)?.content as? TargetContent)?.target ?: return null
                machine.callByName(target, "handleMessage", self)
                return ZERO
            }
        }
        return null
    }

    private class TargetContent(val target: Value)

    // endregion

    private fun otherwise(owner: String, returnType: String, args: List<Value>): Value {
        collectCallbacks(owner, args.drop(1))
        if (returnType == "V") return ZERO
        val self = args.firstOrNull()
        // Построители возвращают сами себя: AlertDialog.Builder.setTitle(…).setMessage(…).
        if (self is Instance && returnType == self.type) return self
        return Unknown(returnType, args.any { dependsOnDialed(it) })
    }

    /** Кнопка окна или другой обработчик, который система вызовет позже. */
    private fun collectCallbacks(owner: String, args: List<Value>) {
        if (owner in QUIET) return
        for (arg in args) {
            if (arg is Instance && machine.isFromApp(arg.type) && !machine.isContext(arg.type)) trace.callbacks += arg.type
        }
    }

    fun newIntent(action: String, data: Value): Value =
        Instance("Landroid/content/Intent;", IntentContent(action = Text(action), data = newUri(data)))

    companion object {
        const val CONTEXT = "Landroid/content/Context;"
        private const val DEFAULT_SDK = 34
        private const val GUAVA_IMMUTABLE = "Lcom/google/common/collect/Immutable"
        private const val MAX_RANGE = 10_000
        private const val MAX_ASSET = 1_000_000
        private const val ENUM_NAME = "\$name"
        private const val ENUM_ORDINAL = "\$ordinal"
        private const val NAME_NOT_FOUND = "Landroid/content/pm/PackageManager\$NameNotFoundException;"
        private val NUMBER_CLEANERS = setOf("stripSeparators", "normalizeNumber", "extractNetworkPortion", "convertKeypadLettersToDigits")
        private val NUMBER = Regex("""\d{1,15}""")
        private val SYSTEM_PREFIXES = listOf("android.", "java.", "com.android.internal.")
        private val QUIET = setOf("Ljava/lang/Object;", "Landroid/util/Log;")
        private val PACKAGE_LOOKUPS = setOf(
            "getApplicationInfo", "getPackageInfo", "getPackageUid", "getPackageGids", "getApplicationEnabledSetting",
            "getLaunchIntentForPackage", "getApplicationInfoAsUser", "getPackageInfoAsUser", "getResourcesForApplication",
        )
        private val COLLECTIONS = setOf(
            "Ljava/util/ArrayList;", "Ljava/util/LinkedList;", "Ljava/util/HashSet;", "Ljava/util/LinkedHashSet;", "Ljava/util/TreeSet;",
            "Ljava/util/Vector;", "Ljava/util/ArrayDeque;", "Ljava/util/concurrent/CopyOnWriteArrayList;", "Landroid/util/ArraySet;",
        )
        private val MAPS = setOf(
            "Ljava/util/HashMap;", "Ljava/util/LinkedHashMap;", "Ljava/util/TreeMap;", "Ljava/util/concurrent/ConcurrentHashMap;",
            "Landroid/util/ArrayMap;", "Landroid/util/SparseArray;", "Ljava/util/Hashtable;",
        )
        private val PROVIDER_CHANGES = setOf("insert", "update", "delete", "bulkInsert", "applyBatch", "call")
        private val INTENT_CHANGES = Regex("^(set|add|remove|replace|fill)")
        private val LAUNCHES = buildMap {
            for (name in listOf("startActivity", "startActivityAsUser", "startActivityForResult", "startActivityIfNeeded")) put(name, ComponentKind.ACTIVITY)
            for (name in listOf("startService", "startForegroundService", "startServiceAsUser", "bindService", "startForegroundServiceAsUser")) put(name, ComponentKind.SERVICE)
            for (name in listOf(
                "sendBroadcast", "sendBroadcastAsUser", "sendOrderedBroadcast", "sendOrderedBroadcastAsUser", "sendStickyBroadcast",
                "sendStickyBroadcastAsUser",
            )) put(name, ComponentKind.RECEIVER)
        }

        /** `com.example.Main` → `Lcom/example/Main;` */
        fun typeName(className: String) = "L${className.replace('.', '/')};"

        /** `Lcom/example/Main;` → `com.example.Main` */
        fun className(type: String) = type.removePrefix("L").removeSuffix(";").replace('/', '.')
    }
}
