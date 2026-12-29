package ru.antikiller.analyzer.killers

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KillerBaseTest {
    private val base = KillerBase.parse(File(System.getProperty("antikiller.killers"), "base.json").readText())

    private fun packages(level: DisableLevel) = base.killers.filter { it.level == level }.map { it.packageName }.toSet()

    @Test
    fun `levels match the spec`() {
        assertEquals(
            setOf(
                "com.pri.screenoff.killer", "com.mediatek.duraspeed", "com.evenwell.powersaving.g3", "com.evenwell.batteryprotect",
                "com.evenwell.emm", "com.huawei.powergenie",
            ),
            packages(DisableLevel.RECOMMENDED),
        )
        assertEquals(
            setOf(
                "com.agui.appblock", "com.transsion.phonemaster", "com.hihonor.powergenie", "com.oplus.athena", "com.oplus.battery",
                "com.vivo.pem", "com.iqoo.powersaving", "com.samsung.android.lool", "com.asus.mobilemanager",
            ),
            packages(DisableLevel.CAREFUL),
        )
        assertEquals(
            setOf(
                "com.miui.powerkeeper", "com.miui.securitycenter", "com.coloros.safecenter", "com.huawei.systemmanager",
                "com.hihonor.systemmanager", "com.asus.powersaver",
            ),
            packages(DisableLevel.KEEP),
        )
    }

    @Test
    fun `only the two killers of the reference phone are verified`() {
        assertEquals(setOf("com.pri.screenoff.killer", "com.mediatek.duraspeed"), base.killers.filter { it.verified }.map { it.packageName }.toSet())
    }

    @Test
    fun `careful and forbidden levels name the consequences`() {
        base.killers.filter { it.level != DisableLevel.RECOMMENDED }.forEach { assertNotNull(it.loss, it.packageName) }
    }

    @Test
    fun `system parts are protected`() {
        val system = listOf(
            "android", "com.android.systemui", "com.android.settings", "com.android.phone", "com.android.shell",
            "com.android.providers.settings", "com.android.providers.telephony", "com.android.packageinstaller",
            "com.google.android.packageinstaller", "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.google.android.gms",
        )
        (system + packages(DisableLevel.KEEP)).forEach { assertTrue(base.isProtected(it), it) }
        (packages(DisableLevel.RECOMMENDED) + packages(DisableLevel.CAREFUL) + "com.androidx.app").forEach { assertFalse(base.isProtected(it), it) }
    }

    @Test
    fun `duraspeed is switched off before its package`() {
        val switch = assertNotNull(base.find("com.mediatek.duraspeed")?.switchOff)
        assertEquals(listOf(SettingsTable.GLOBAL to "0", SettingsTable.SYSTEM to "0"), switch.settings.map { it.table to it.off })
        assertEquals(listOf("1", "1"), switch.settings.map { it.on })
        assertEquals("dumpsys duraspeed screenoffclean false", switch.commands.single().off)
    }
}
