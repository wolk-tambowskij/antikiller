package ru.antikiller.analyzer.codes

import ru.antikiller.analyzer.Device
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.KnownFact
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.ApkFormatException
import ru.antikiller.analyzer.apk.AppManifest
import ru.antikiller.analyzer.apk.AppResources
import ru.antikiller.analyzer.apk.ComponentInfo
import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.apk.IntentFilterInfo
import ru.antikiller.analyzer.apk.LabelRef
import ru.antikiller.analyzer.vm.Budget
import ru.antikiller.analyzer.vm.Launch
import ru.antikiller.analyzer.vm.Library
import ru.antikiller.analyzer.vm.Program
import java.util.concurrent.CancellationException

/** Пределы разбора одного приложения. На телефоне память приложения ограничена 256–512 МБ. */
data class AnalyzerLimits(
    val timeoutMillis: Long = 30_000,
    val maxLoadedDexBytes: Long = 64L shl 20,
)

/**
 * Ищет секретные коды в одном системном приложении. Файлы только читает.
 *
 * @param scanLiterals искать ли коды вида `*#899#`: только для «Телефона» и инженерных меню
 */
class PackageAnalyzer(
    private val apk: ApkArchive,
    private val resources: AppResources,
    device: Device,
    private val scanLiterals: Boolean = false,
    private val limits: AnalyzerLimits = AnalyzerLimits(),
    private val isCancelled: () -> Boolean = { false },
) {
    private val device = RecordingDevice(device)

    /**
     * @throws ApkFormatException если не читается даже манифест
     * @throws CancellationException если разбор отменили
     */
    fun analyze(manifest: AppManifest = AppManifest.read(apk)): PackageReport = examine(manifest).copy(facts = device.facts())

    private fun examine(manifest: AppManifest): PackageReport {
        if (!manifest.hasCode) return PackageReport(manifest.packageName, manifest.versionCode, emptyList())
        val receivers = manifest.receivers.filter { it.enabled }.flatMap { receiver ->
            receiver.filters.filter(::isSecretCode).map { receiver to it }
        }
        if (receivers.isEmpty() && !scanLiterals) return PackageReport(manifest.packageName, manifest.versionCode, emptyList())
        // Исполнение чужого кода требует глубокой вложенности: обычному потоку Android стека не хватит.
        var report: Result<PackageReport>? = null
        val worker = Thread(null, { report = runCatching { analyze(manifest, receivers) } }, "code-analyzer", STACK_BYTES)
        worker.start()
        worker.join()
        return report!!.getOrElse { e ->
            if (e is CancellationException) throw e
            val kind = if (e is OutOfMemoryError || e is StackOverflowError) ProblemKind.TOO_LARGE else ProblemKind.UNREADABLE
            val declared = declared(manifest, receivers)
            PackageReport(manifest.packageName, manifest.versionCode, declared, PackageProblem(kind, e.message ?: e.javaClass.simpleName))
        }
    }

    private fun analyze(manifest: AppManifest, receivers: List<Pair<ComponentInfo, IntentFilterInfo>>): PackageReport {
        val budget = Budget(System.nanoTime() + limits.timeoutMillis * 1_000_000, isCancelled)
        val dex = DexClasses(apk, limits.maxLoadedDexBytes)
        val program = Program(apk, manifest, dex, resources, device, budget)
        val risks = RiskScan(program)
        val found = ArrayList<FoundCode>()
        var problem: PackageProblem? = null

        if (dex.isEmpty) {
            val hidden = receivers.any { (_, filter) -> filter.hosts.isEmpty() }
            return PackageReport(
                manifest.packageName, manifest.versionCode, declared(manifest, receivers),
                if (hidden || scanLiterals) PackageProblem(ProblemKind.NO_CODE) else null,
            )
        }

        for ((receiver, filter) in receivers) {
            val action = filter.actions.firstOrNull { SECRET.containsMatchIn(it) } ?: filter.actions.firstOrNull() ?: continue
            val scheme = filter.schemes.firstOrNull { SECRET.containsMatchIn(it) } ?: filter.schemes.firstOrNull() ?: DEFAULT_SCHEME
            val type = Library.typeName(receiver.targetClass)
            val entry = Explorer.Entry { machine, code -> machine.deliver(type, action, scheme, code) }
            val inner = WrappedReceivers(dex).handlers(type).map { handler ->
                Explorer.Entry { machine, code -> machine.deliver(handler, action, scheme, code) }
            }

            fun add(code: String, source: CodeSource, behaviour: Behaviour) {
                found += describe(manifest, program, risks, code, source, action, receiver.className, behaviour)
            }

            val hosts = filter.hosts.filter { '*' !in it }.distinct()
            for (host in hosts) {
                val explorer = Explorer(program, budget)
                val direct = inner.map { explorer.declaredCode(it, host) }.firstOrNull { !it.isEmpty() }
                add(host, CodeSource.DECLARED, direct ?: explorer.declaredCode(entry, host))
            }
            if (hosts.size == filter.hosts.distinct().size && hosts.isNotEmpty()) continue

            var explorer = Explorer(program, budget)
            var hidden = inner.fold(emptyMap<String, Behaviour>()) { known, next -> explorer.hiddenCodes(next) + known }
            if (hidden.isEmpty() || explorer.isIncomplete) {
                explorer = Explorer(program, budget)
                hidden = explorer.hiddenCodes(entry) + hidden
            }
            hidden.forEach { (code, behaviour) -> add(code, CodeSource.HIDDEN, behaviour) }
            if (hidden.isEmpty() || explorer.isIncomplete) {
                problem = PackageProblem(ProblemKind.INCOMPLETE, receiver.className)
                StaticSearch(program).codes(type).filter { it !in hidden }.forEach { code ->
                    found += FoundCode(
                        manifest.packageName, manifest.versionCode, code, CodeSource.HIDDEN,
                        CodeState.CONDITION_UNVERIFIED, action, receiver.className,
                    )
                }
            }
        }
        if (scanLiterals) {
            LiteralSearch(program, budget).codes().forEach { (code, behaviour) ->
                found += describe(manifest, program, risks, code, CodeSource.DIALER, null, null, behaviour)
            }
        }
        if (budget.isOver) problem = PackageProblem(ProblemKind.TOO_LARGE)
        // Один код могут обрабатывать несколько приёмников: оставляем самую полную запись.
        val unique = found.groupBy { it.code }.values.map { same -> same.minWith(compareBy({ it.source }, { it.state })) }
        return PackageReport(manifest.packageName, manifest.versionCode, unique, problem)
    }

    private fun declared(manifest: AppManifest, receivers: List<Pair<ComponentInfo, IntentFilterInfo>>) =
        receivers.flatMap { (receiver, filter) ->
            filter.hosts.filter { '*' !in it }.map { host ->
                FoundCode(
                    manifest.packageName, manifest.versionCode, host, CodeSource.DECLARED,
                    action = filter.actions.firstOrNull(), receiver = receiver.className,
                )
            }
        }.distinctBy { it.code }

    private fun describe(
        manifest: AppManifest,
        program: Program,
        risks: RiskScan,
        code: String,
        source: CodeSource,
        action: String?,
        receiver: String?,
        behaviour: Behaviour,
    ): FoundCode {
        val targets = behaviour.launches.flatMap { target(manifest, it) }
        val opened = targets.filter { it.isOwn && it.className != null }.map { Library.typeName(it.className!!) } + behaviour.callbacks
        val signals = behaviour.signals.toList() + opened.distinct().flatMap(risks::component)
        var risk = RiskScan.risk(signals)
        // «Просмотр» обещать нельзя, если не хватило времени или так и не видно, что делает код.
        val isUnclear = program.budget.isOver || behaviour.isPartial || targets.any { !it.isOwn || isObfuscated(program.dex, it) } ||
            targets.isEmpty() && behaviour.signals.isEmpty() && (behaviour.callbacks.isEmpty() || behaviour.messages.isEmpty())
        if (isUnclear) risk = maxOf(risk, Risk.UNVERIFIED)
        return FoundCode(
            packageName = manifest.packageName,
            versionCode = manifest.versionCode,
            code = code,
            source = source,
            state = behaviour.state,
            action = action,
            receiver = receiver,
            handler = behaviour.handler?.let(::className),
            conditions = behaviour.conditions,
            targets = targets,
            messages = behaviour.messages.toList(),
            signals = signals.distinct(),
            // Код, который здесь не действует, запускать в обход его условий нельзя.
            opens = behaviour.opens.takeIf { behaviour.state == CodeState.ACTIVE },
            autoRisk = risk,
        )
    }

    private fun target(manifest: AppManifest, launch: Launch): List<CodeTarget> {
        val isOwnPackage = launch.packageName == null || launch.packageName == manifest.packageName
        val own = when {
            !isOwnPackage -> emptyList()
            launch.className != null -> listOf(launch.className)
            launch.action != null -> manifest.components
                .filter { it.kind == launch.kind && it.filters.any { filter -> launch.action in filter.actions } }
                .map { it.className }
            else -> emptyList()
        }
        if (own.isEmpty()) return listOf(CodeTarget(launch.kind, launch.packageName, launch.className, launch.action))
        return own.map { name ->
            val component = manifest.component(name)
            CodeTarget(launch.kind, manifest.packageName, component?.targetClass ?: name, launch.action, component?.label?.let(::title), isOwn = true)
        }
    }

    /** `Lcom/example/Codes;` → `com.example.Codes` */
    private fun className(type: String) = type.removeSurrounding("L", ";").replace('/', '.')

    private fun title(label: LabelRef): Localized? = label.text?.let { Localized(it) } ?: resources.localized(label.resourceId)

    private fun isObfuscated(dex: DexClasses, target: CodeTarget): Boolean {
        val name = target.className ?: return true
        return name.substringAfterLast('.').length <= 2 || dex.find(Library.typeName(name)) == null
    }

    companion object {
        private const val STACK_BYTES = 32L shl 20
        private const val DEFAULT_SCHEME = "android_secret_code"
        private val ENGINEERING = Regex("""(?i)dialer|incallui|\.phone|engineer|telephony|factory|hwinfo|testmenu|servicemenu|diagnos""")
        internal val SECRET = Regex("""(?i)secret_?code""")

        /** Приёмник секретных кодов: стандартный или с именем, которое придумал производитель. */
        fun isSecretCode(filter: IntentFilterInfo) =
            filter.actions.any { SECRET.containsMatchIn(it) } || filter.schemes.any { SECRET.containsMatchIn(it) }

        /** Стоит ли искать в приложении коды вида `*#899#`: это «Телефон» или инженерное меню. */
        fun mayHoldLiterals(manifest: AppManifest): Boolean =
            ENGINEERING.containsMatchIn(manifest.packageName) ||
                manifest.components.any { component ->
                    component.filters.any { "android.intent.action.DIAL" in it.actions || isSecretCode(it) }
                }
    }
}

/** Запоминает, что программа спрашивала о телефоне: по этому решают, устарел ли разбор. */
private class RecordingDevice(private val real: Device) : Device {
    private val asked = LinkedHashSet<DeviceFact>()

    override fun property(name: String) = real.property(name).also { asked += DeviceFact.Property(name) }
    override fun isReadable(property: String) = real.isReadable(property)
    override fun build(field: String) = real.build(field).also { asked += DeviceFact.Build(field) }
    override fun isInstalled(packageName: String) = real.isInstalled(packageName).also { asked += DeviceFact.Installed(packageName) }

    fun facts() = asked.map { KnownFact(it, real.value(it), real.isReadable(it)) }
}
