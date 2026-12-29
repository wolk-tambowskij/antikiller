package ru.antikiller.analyzer

import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlElement
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.AppResources
import ru.antikiller.analyzer.codes.AnalyzerLimits
import ru.antikiller.analyzer.codes.PackageAnalyzer
import ru.antikiller.analyzer.codes.PackageReport
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FakeDevice(
    private val properties: Map<String, String> = emptyMap(),
    private val build: Map<String, String> = emptyMap(),
    private val installed: Set<String> = emptySet(),
    private val unreadable: Set<String> = emptySet(),
) : Device {
    override fun isReadable(property: String) = property !in unreadable
    override fun property(name: String) = properties[name]
    override fun build(field: String) = build[field]
    override fun isInstalled(packageName: String) = packageName in installed
}

fun <T> codesAsset(name: String, parse: (String) -> T): T = parse(File(System.getProperty("antikiller.codes"), name).readText())

/** Собирает маленькое приложение из текста на smali: так проверяются приёмы, которых нет в эталонных APK. */
class TestApp(private val packageName: String = "com.example") {

    private class Component(val tag: String, val name: String, val action: String?, val scheme: String?, val hosts: List<String>)

    private val components = ArrayList<Component>()
    private val classes = ArrayList<String>()
    private val files = LinkedHashMap<String, ByteArray>()
    private val moreCode = ArrayList<TestApp>()
    private val arrays = HashMap<Int, List<String>>()
    private var hasCode = true
    private var isOverlay = false

    fun receiver(name: String, action: String = STANDARD_ACTION, scheme: String = "android_secret_code", hosts: List<String> = emptyList()) = apply {
        components += Component("receiver", "$packageName.$name", action, scheme, hosts)
    }

    fun activity(name: String) = apply { components += Component("activity", "$packageName.$name", null, null, emptyList()) }

    fun service(name: String) = apply { components += Component("service", "$packageName.$name", null, null, emptyList()) }

    fun smali(code: String) = apply { classes += code.trimIndent() }

    fun file(path: String, text: String) = apply { files[path] = text.toByteArray() }

    fun array(id: Int, vararg items: String) = apply { arrays[id] = items.toList() }

    /** Классы [other] попадут в отдельный dex, как у больших приложений. */
    fun code(other: TestApp) = apply { moreCode += other }

    fun withoutCode() = apply { hasCode = false }

    fun overlay() = apply { isOverlay = true }

    /** Класс с одним методом, остальное одинаково. */
    fun type(name: String, parent: String, vararg methods: String) = smali(
        """
        .class public L${packageName.replace('.', '/')}/$name;
        .super $parent
        .method public constructor <init>()V
            .registers 1
            invoke-direct {p0}, $parent-><init>()V
            return-void
        .end method
        """.trimIndent() + "\n" + methods.joinToString("\n") { it.trimIndent() },
    )

    /** Приёмник, в начале которого набранный код уже лежит в `v0`. Свободны регистры `v1`–`v6`. */
    fun secretReceiver(name: String, body: String) = type(
        name, "Landroid/content/BroadcastReceiver;",
        """
        .method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V
            .registers 10
            invoke-virtual {p2}, Landroid/content/Intent;->getData()Landroid/net/Uri;
            move-result-object v0
            invoke-virtual {v0}, Landroid/net/Uri;->getHost()Ljava/lang/String;
            move-result-object v0
        """.trimIndent() + "\n" + body.trimIndent() + "\n    return-void\n.end method",
    )

    fun analyze(
        device: Device = FakeDevice(),
        scanLiterals: Boolean = false,
        limits: AnalyzerLimits = AnalyzerLimits(),
        isCancelled: () -> Boolean = { false },
    ): PackageReport {
        val resources = object : AppResources {
            override fun stringArray(id: Int) = arrays[id]
            override fun string(id: Int, language: String): String? = null
        }
        return open { PackageAnalyzer(it, resources, device, scanLiterals, limits, isCancelled).analyze() }
    }

    fun <T> open(action: (ApkArchive) -> T): T {
        val file = Files.createTempFile("antikiller", ".apk").toFile()
        try {
            write(file)
            return ApkArchive(file).use(action)
        } finally {
            file.delete()
        }
    }

    private fun write(target: File) = ZipOutputStream(target.outputStream()).use { zip ->
        fun entry(name: String, bytes: ByteArray) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
        entry("AndroidManifest.xml", manifest())
        if (classes.isNotEmpty()) entry("classes.dex", dex())
        moreCode.forEachIndexed { index, other -> entry("classes${index + 2}.dex", other.dex()) }
        files.forEach { (name, bytes) -> entry(name, bytes) }
    }

    private fun dex(): ByteArray {
        val directory = Files.createTempDirectory("antikiller-smali").toFile()
        try {
            val sources = classes.mapIndexed { index, text -> File(directory, "$index.smali").apply { writeText(text) }.path }
            val output = File(directory, "classes.dex")
            val options = SmaliOptions().apply {
                apiLevel = 30
                outputDexFile = output.path
                verboseErrors = true
            }
            check(Smali.assemble(options, sources)) { "smali не собрался" }
            return output.readBytes()
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun manifest(): ByteArray {
        val block = AndroidManifestBlock.empty()
        block.packageName = packageName
        block.versionCode = 7
        val application = block.getOrCreateApplicationElement()
        if (isOverlay) block.manifestElement.newElement("overlay")
        if (!hasCode) application.getOrCreateAndroidAttribute("hasCode", 0x0101000c).setValueAsBoolean(false)
        for (component in components) {
            val element = application.newElement(component.tag)
            element.android("name", 0x01010003, component.name)
            if (component.action != null) {
                val filter = element.newElement("intent-filter")
                filter.newElement("action").android("name", 0x01010003, component.action)
                for (host in component.hosts.ifEmpty { listOf(null) }) {
                    val data = filter.newElement("data")
                    data.android("scheme", 0x01010027, component.scheme!!)
                    host?.let { data.android("host", 0x01010028, it) }
                }
            }
        }
        block.refreshFull()
        return ByteArrayOutputStream().also { block.writeBytes(it) }.toByteArray()
    }

    private fun ResXmlElement.android(name: String, id: Int, value: String) = getOrCreateAndroidAttribute(name, id).setValueAsString(value)

    companion object {
        const val STANDARD_ACTION = "android.provider.Telephony.SECRET_CODE"
    }
}
