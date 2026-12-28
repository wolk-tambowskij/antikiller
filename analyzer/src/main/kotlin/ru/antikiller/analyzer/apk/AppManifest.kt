package ru.antikiller.analyzer.apk

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlAttribute
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import java.io.ByteArrayInputStream

enum class ComponentKind { ACTIVITY, SERVICE, RECEIVER, PROVIDER }

data class IntentFilterInfo(
    val actions: List<String>,
    val schemes: List<String>,
    val hosts: List<String>,
)

data class ComponentInfo(
    val kind: ComponentKind,
    val className: String,
    val enabled: Boolean,
    val filters: List<IntentFilterInfo>,
    /** Настоящий класс для `activity-alias`, иначе совпадает с [className]. */
    val targetClass: String = className,
    val label: LabelRef? = null,
)

/** Подпись из манифеста: готовый текст или ссылка на строку ресурсов. */
data class LabelRef(val text: String?, val resourceId: Int)

data class AppManifest(
    val packageName: String,
    val versionCode: Long,
    val label: LabelRef?,
    val components: List<ComponentInfo>,
    /** false: в приложении только ресурсы, например накладка на другое приложение. Кодам взяться неоткуда. */
    val hasCode: Boolean = true,
) {
    val receivers get() = components.filter { it.kind == ComponentKind.RECEIVER }

    fun component(className: String) = components.firstOrNull { it.className == className }

    companion object {
        fun read(apk: ApkArchive): AppManifest {
            val bytes = apk.read("AndroidManifest.xml") ?: throw ApkFormatException("no AndroidManifest.xml")
            return parse(bytes)
        }

        fun parse(bytes: ByteArray): AppManifest {
            val block = try {
                AndroidManifestBlock.load(ByteArrayInputStream(bytes))
            } catch (e: Exception) {
                throw ApkFormatException("manifest: ${e.message}")
            }
            val packageName = block.packageName ?: throw ApkFormatException("manifest: no package name")
            val application = block.applicationElement
            val components = application?.children().orEmpty().mapNotNull { element ->
                val kind = KINDS[element.name] ?: return@mapNotNull null
                val name = element.text(ATTR_NAME)?.let { fullName(packageName, it) } ?: return@mapNotNull null
                val target = element.text(ATTR_TARGET_ACTIVITY)?.let { fullName(packageName, it) } ?: name
                ComponentInfo(
                    kind = kind,
                    className = name,
                    enabled = element.bool(ATTR_ENABLED, true),
                    filters = element.children().filter { it.name == "intent-filter" }.map(::filter),
                    targetClass = target,
                    label = element.label(),
                )
            }
            val root = block.manifestElement
            val major = root?.searchAttributeByResourceId(ATTR_VERSION_CODE_MAJOR)?.data ?: 0
            val minor = block.versionCode ?: 0
            return AppManifest(
                packageName = packageName,
                versionCode = (major.toLong() shl 32) or (minor.toLong() and 0xffffffffL),
                label = application?.label(),
                components = components,
                // Старые прошивки не помечают накладки отдельно.
                hasCode = application?.bool(ATTR_HAS_CODE, true) == true && root?.children().orEmpty().none { it.name == "overlay" },
            )
        }

        private fun filter(element: ResXmlElement): IntentFilterInfo {
            val data = element.children().filter { it.name == "data" }
            return IntentFilterInfo(
                actions = element.children().filter { it.name == "action" }.mapNotNull { it.text(ATTR_NAME) },
                schemes = data.mapNotNull { it.text(ATTR_SCHEME) },
                hosts = data.mapNotNull { it.text(ATTR_HOST) },
            )
        }

        private fun fullName(packageName: String, name: String) = when {
            name.startsWith(".") -> packageName + name
            '.' !in name -> "$packageName.$name"
            else -> name
        }

        private fun ResXmlElement.children(): List<ResXmlElement> =
            buildList { this@children.elements.forEachRemaining { add(it as ResXmlElement) } }

        private fun ResXmlElement.attribute(id: Int): ResXmlAttribute? = searchAttributeByResourceId(id)

        private fun ResXmlElement.text(id: Int): String? {
            val attribute = attribute(id) ?: return null
            // Код вида 4636 может лежать в манифесте числом, а не строкой.
            return when (attribute.valueType) {
                ValueType.STRING -> attribute.valueAsString
                ValueType.DEC -> attribute.data.toString()
                ValueType.REFERENCE -> null
                else -> attribute.valueAsString
            }
        }

        private fun ResXmlElement.bool(id: Int, default: Boolean): Boolean {
            val attribute = attribute(id) ?: return default
            return if (attribute.valueType == ValueType.BOOLEAN) attribute.data != 0 else default
        }

        private fun ResXmlElement.label(): LabelRef? {
            val attribute = attribute(ATTR_LABEL) ?: return null
            return if (attribute.valueType == ValueType.REFERENCE) LabelRef(null, attribute.data)
            else LabelRef(attribute.valueAsString, 0)
        }

        private val KINDS = mapOf(
            "activity" to ComponentKind.ACTIVITY,
            "activity-alias" to ComponentKind.ACTIVITY,
            "service" to ComponentKind.SERVICE,
            "receiver" to ComponentKind.RECEIVER,
            "provider" to ComponentKind.PROVIDER,
        )

        private const val ATTR_LABEL = 0x01010001
        private const val ATTR_NAME = 0x01010003
        private const val ATTR_HAS_CODE = 0x0101000c
        private const val ATTR_ENABLED = 0x0101000e
        private const val ATTR_TARGET_ACTIVITY = 0x01010202
        private const val ATTR_SCHEME = 0x01010027
        private const val ATTR_HOST = 0x01010028
        private const val ATTR_VERSION_CODE_MAJOR = 0x01010576
    }
}

class ApkFormatException(message: String) : Exception(message)
