package ru.antikiller.app.killers

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import ru.antikiller.adb.system.RunningProcess

/** Приложения этого телефона, какими их видит Android. Читается без подключения. */
class PhoneApps(private val context: Context) : InstalledApps {
    private val packages: PackageManager = context.packageManager

    private val byProcess: Map<String, String> by lazy {
        val apps = packages.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
        // В одном процессе бывает несколько пакетов: главный тот, чьим именем процесс назван.
        apps.sortedBy { it.packageName == it.processName }.associate { it.processName to it.packageName }
    }

    override fun state(packageName: String): PackageState = when (val info = find(packageName)) {
        null -> PackageState.MISSING
        else -> when {
            info.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> PackageState.REMOVED
            info.enabled -> PackageState.ENABLED
            else -> PackageState.DISABLED
        }
    }

    override fun ownerOf(process: String): String? {
        val name = process.substringBefore(':')
        return byProcess[name] ?: name.takeIf { state(it) != PackageState.MISSING }
    }

    /** Номера процессов приложения, в том числе дополнительных: `пакет:имя`. */
    fun pidsOf(packageName: String, running: List<RunningProcess>): List<Int> = running.filter { process ->
        val name = process.name.substringBefore(':')
        name == packageName || byProcess[name] == packageName
    }.map { it.pid }

    override val closedByOwnerFrom: Set<String> by lazy {
        launchers() + resolve(Intent(Settings.ACTION_SETTINGS)) +
            setOf("com.android.systemui", "com.android.settings", "com.android.shell", context.packageName)
    }

    private fun find(packageName: String): ApplicationInfo? = try {
        packages.getApplicationInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Приложения, без которых телефоном нельзя пользоваться. */
    fun inUse(): Set<String> {
        val telecom = context.getSystemService(TelecomManager::class.java)
        val keyboards = context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList.orEmpty().map { it.packageName }
        return launchers() + keyboards + resolve(Intent(Settings.ACTION_SETTINGS)) +
            resolve(Intent(Intent.ACTION_VIEW).setDataAndType(null, "application/vnd.android.package-archive")) +
            setOfNotNull(
                telecom?.defaultDialerPackage, telecom?.systemDialerPackageOrNull(), Telephony.Sms.getDefaultSmsPackage(context),
                WebView.getCurrentWebViewPackage()?.packageName, context.packageName,
            )
    }

    private fun launchers() = resolve(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))

    private fun resolve(intent: Intent): Set<String> = packages.queryIntentActivities(intent, 0).mapTo(HashSet()) { it.activityInfo.packageName }

    private fun TelecomManager.systemDialerPackageOrNull(): String? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) systemDialerPackage else null
}
