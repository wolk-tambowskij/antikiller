package ru.antikiller.analyzer.codes

import ru.antikiller.analyzer.SignalKind

/** Признаки из раздела «Уровень риска». Общие для исполнения и для просмотра кода. */
internal class SignalRules {

    /** Разбор имён регулярными выражениями на Android дорогой, а вызовы повторяются: каждое имя разбирается один раз. */
    private val rules = HashMap<String, HashMap<String, Rule>>()

    private class Rule(
        /** Признак, который виден по одному имени. */
        val signal: Pair<SignalKind, String>?,
        /** Признак, к которому добавляется первая строка аргументов: имя свойства или настройки. */
        val named: SignalKind? = null,
        val mayWriteFile: Boolean = false,
        val isShell: Boolean = false,
    ) {
        val isHarmless = signal == null && named == null && !mayWriteFile && !isShell
    }

    /** @param texts известные строковые аргументы вызова, по порядку */
    inline fun ofCall(owner: String, name: String, texts: () -> List<String>): Pair<SignalKind, String>? {
        if (isHarmless(owner, name)) return null
        return ofCall(owner, name, texts())
    }

    fun isHarmless(owner: String, name: String) = rule(owner, name).isHarmless

    fun ofCall(owner: String, name: String, texts: List<String>): Pair<SignalKind, String>? {
        val rule = rule(owner, name)
        rule.signal?.let { return it }
        rule.named?.let { return it to (texts.firstOrNull() ?: name) }
        if (rule.mayWriteFile) texts.firstOrNull(::isSystemFile)?.let { return SignalKind.SYSTEM_FILE_WRITE to it }
        return if (rule.isShell) ofCommand(texts) else null
    }

    private fun rule(owner: String, name: String) = rules.getOrPut(owner) { HashMap() }.getOrPut(name) { create(owner, name) }

    private fun create(owner: String, name: String): Rule {
        val simple = owner.substringAfterLast('/').removeSuffix(";")
        val writes = WRITES.matches(name)
        val signal = when {
            WIPE_METHODS.matches(name) -> SignalKind.FACTORY_RESET to name
            name == "nvResetConfig" -> SignalKind.NVRAM_WRITE to name
            writes && NVRAM.containsMatchIn(name) -> SignalKind.NVRAM_WRITE to name
            writes && NVRAM.containsMatchIn(simple) -> SignalKind.NVRAM_WRITE to "$simple.$name"
            owner == "Landroid/os/PowerManager;" && (name.startsWith("reboot") || name.startsWith("shutdown")) ->
                SignalKind.REBOOT to name
            owner == "Landroid/telephony/TelephonyManager;" && TELEPHONY_CHANGES.matches(name) -> SignalKind.RADIO to name
            name == "setComponentEnabledSetting" || name == "setApplicationEnabledSetting" -> SignalKind.COMPONENT_STATE to name
            else -> null
        }
        val named = when {
            owner == "Landroid/os/SystemProperties;" && name == "set" -> SignalKind.PROPERTY_SET
            name.startsWith("put") && SETTINGS_OWNER.matches(owner) -> SignalKind.SETTING_PUT
            else -> null
        }
        return Rule(
            signal = signal ?: if (named == null && CHARGING.matches(name)) SignalKind.CHARGING to name else null,
            named = named,
            mayWriteFile = writes || owner in WRITER_CLASSES && name == "<init>",
            isShell = isShell(owner, name),
        )
    }

    companion object {
        private val WIPE_METHODS = Regex("""rebootWipe.*|wipe(Data|Device|Euicc|Partition|AdoptableDisks|EuiccData).*|clearApplicationUserData|factoryReset.*|masterClear.*|eraseSubscriptions|performFactoryReset.*""")
        private val NVRAM = Regex("""(?i)nv_?(ram|data)""")
        private val WRITES = Regex("""(?i).*(write|save|store|erase|clear|reset|restore|update|set|put).*""")
        private val SETTINGS_OWNER = Regex("""Landroid/provider/Settings\$(System|Secure|Global);""")
        private val CHARGING = Regex("""(?i)(enable|disable|set|stop|start|switch).*charg(e|ing)(?!rInfo).*""")
        private val HARMLESS_COMMAND = Regex("""\s*(cat|getprop|ls|sync|mount|ps|top|df|uname|id|dumpsys|logcat|date|free)(\s[^;|&>]*)?""")
        private val TELEPHONY_CHANGES = Regex("""setPreferredNetworkType.*|setAllowedNetworkTypes.*|setRadio.*|toggleRadio.*|invokeOemRil.*|setDataEnabled.*|setImsProvisioning.*|setProvisioning.*|nvWrite.*|shutdownRadio|setNetworkSelectionMode.*""")
        private val WRITER_CLASSES = setOf(
            "Ljava/io/FileOutputStream;", "Ljava/io/FileWriter;", "Ljava/io/RandomAccessFile;", "Ljava/io/PrintWriter;",
        )

        fun ofString(text: String): Pair<SignalKind, String>? = when {
            "FACTORY_RESET" in text || "MASTER_CLEAR" in text || "--wipe_data" in text -> SignalKind.FACTORY_RESET to text
            text == "android.intent.action.REBOOT" || text.endsWith("ACTION_REQUEST_SHUTDOWN") -> SignalKind.REBOOT to text
            text.startsWith("setprop ") -> SignalKind.PROPERTY_SET to text
            text.startsWith("settings put ") -> SignalKind.SETTING_PUT to text
            else -> null
        }

        /** Метод, который пишет в файл, каким бы способом путь в него ни попал. */
        fun isFileWriter(owner: String, name: String) =
            owner in WRITER_CLASSES && name == "<init>" || owner == "Ljava/nio/file/Files;" && name.startsWith("write")

        fun isShell(owner: String, name: String) =
            owner == "Ljava/lang/Runtime;" && name == "exec" || owner == "Ljava/lang/ProcessBuilder;" && name == "start"

        private fun ofCommand(texts: List<String>): Pair<SignalKind, String>? {
            val command = texts.firstOrNull() ?: return SignalKind.SHELL_COMMAND to ""
            return when {
                HARMLESS_COMMAND.matches(command) -> null
                Regex("""\breboot\b""").containsMatchIn(command) -> SignalKind.REBOOT to command
                else -> SignalKind.SHELL_COMMAND to command
            }
        }

        fun isSystemFile(path: String) = path.startsWith("/sys/") || path.startsWith("/proc/")
    }
}
