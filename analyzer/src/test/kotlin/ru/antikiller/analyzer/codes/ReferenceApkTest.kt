package ru.antikiller.analyzer.codes

import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.FakeDevice
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.apk.ApkArchive
import ru.antikiller.analyzer.apk.AppManifest
import ru.antikiller.analyzer.apk.ArscResources
import ru.antikiller.analyzer.codesAsset
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Сверка с таблицами из задания на APK с эталонного телефона. Чужие файлы в репозиторий не входят:
 * положи их в `testdata/`, иначе эти тесты пропускаются.
 */
class ReferenceApkTest {

    private val device = FakeDevice(
        properties = mapOf(
            "ro.odm.cust" to "pcba-sea",
            "ro.odm.pcba_oversea_customer" to "guanqun",
            "ro.odm.factory_stk_version_dialog" to "0",
        ),
        build = mapOf("BRAND" to "RugOne"),
        installed = setOf("com.mediatek.engineermode"),
    )
    private val dictionary = codesAsset("dictionary.json") { CodeDictionary.parse(it) }
    private val formats = codesAsset("formats.json") { DialFormats.parse(it) }

    private fun <T> open(packageName: String, versionCode: Long, action: (ApkArchive, AppManifest) -> T): T {
        val file = File(System.getProperty("antikiller.testdata"), "$packageName.apk")
        if (!file.exists()) println("ПРОПУЩЕНО: нет ${file.path}. Файл с телефона передаёт владелец, см. docs/testing.md")
        assumeTrue("нет testdata/${file.name}", file.exists())
        return ApkArchive(file).use { apk ->
            val manifest = AppManifest.read(apk)
            assertEquals(versionCode, manifest.versionCode, "таблицы проверены для другой версии $packageName")
            action(apk, manifest)
        }
    }

    private fun report(packageName: String, versionCode: Long): PackageReport =
        open(packageName, versionCode) { apk, manifest -> PackageAnalyzer(apk, ArscResources(apk), device).analyze(manifest) }

    private fun PackageReport.codes(state: CodeState) = codes.filter { it.state == state }.map { it.code }.toSet()

    private fun String.codes() = split(",").map { it.trim() }.toSet()

    @Test
    fun `factorytest matches the tables`() {
        val report = report(FACTORY_TEST, 161260407)
        assertNull(report.problem)

        val expected = VIEW + SETTINGS + DANGER
        assertEquals(expected, report.codes(CodeState.ACTIVE))
        assertEquals("520219, 6601, 8810".codes(), report.codes(CodeState.TARGET_UNAVAILABLE))
        assertEquals(
            ("1107, 12, 13, 1234, 722299, 727, 888, 999, 74655577, 74657799, 8613, 8615, 8617, 8689, 8801, 8805, 8823, " +
                "55000, 55228, 55999, 0000, 0, 77, 78, 18375, 8811, 9922").codes(),
            report.codes(CodeState.OTHER_VARIANT),
        )
        assertEquals(emptySet(), report.codes(CodeState.CONDITION_UNVERIFIED))

        // Эти коды AntiKiller выполняет сам, без «Телефона»: они только открывают экран.
        assertEquals(expected - "8808, 43986, 43987, 272285, 8814, 267934".codes(), report.codes.filter { it.opens != null }.map { it.code }.toSet())

        // Без словаря все опасные коды должны остаться опасными, а меняющие настройки не сойти за просмотр.
        val auto = report.codes.associate { it.code to it.autoRisk }
        for (code in DANGER) assertEquals(Risk.DANGER, auto[code], code)
        for (code in SETTINGS) assertTrue(auto.getValue(code) >= Risk.UNVERIFIED, "$code: ${auto[code]}")
        assertEquals(Risk.CHANGES_SETTINGS, auto["8814"], "отключение зарядки")

        // Со словарём риск совпадает с таблицей полностью.
        val entries = CodeCatalog.build(listOf(report), dictionary, formats, hasTelephony = false).associateBy { it.found.code }
        for (code in VIEW) assertEquals(Risk.VIEW, entries.getValue(code).risk, code)
        for (code in SETTINGS) assertEquals(Risk.CHANGES_SETTINGS, entries.getValue(code).risk, code)
        for (code in DANGER) assertEquals(Risk.DANGER, entries.getValue(code).risk, code)
        for (code in expected) assertEquals("*#*#$code#*#*", entries.getValue(code).dial?.text)
    }

    @Test
    fun `factorytest explains why a target is unavailable`() {
        val codes = report(FACTORY_TEST, 161260407).codes.associateBy { it.code }
        assertEquals(
            listOf(DeviceFact.Installed("com.pri.versionchecker") to "true"),
            codes.getValue("6601").conditions.map { it.fact to it.required },
        )
        assertTrue(codes.getValue("520219").conditions.any { it.fact == DeviceFact.Installed("com.ndt.sidekey") })
        assertEquals(
            listOf(DeviceFact.Property("ro.odm.ddr_install_sdcard") to null),
            codes.getValue("8810").conditions.map { it.fact to it.actual },
        )
        val lava = codes.getValue("8811").conditions.single()
        assertEquals(DeviceFact.Build("BRAND"), lava.fact)
        assertEquals("LAVA" to "RugOne", lava.required to lava.actual)
        assertEquals("PrizeHwInfo", codes.getValue("8802").targets.single().className?.substringAfterLast('.'))
    }

    @Test
    fun `version that was not checked gets the stricter risk`() {
        val report = report(FACTORY_TEST, 161260407)
        val updated = report.copy(codes = report.codes.map { it.copy(versionCode = it.versionCode + 1) })
        val entries = CodeCatalog.build(listOf(updated), dictionary, formats, hasTelephony = false).associateBy { it.found.code }
        assertEquals(Risk.DANGER, entries.getValue("8188").risk)
        assertEquals(Risk.DANGER, entries.getValue("8804").risk)
        assertEquals(Risk.VIEW, entries.getValue("8813").risk)
    }

    @Test
    fun `pcbafeaturex has exactly one code and it is dangerous`() {
        val report = report("com.pri.pcbafeaturex", 160261013)
        val code = report.codes.single()
        assertEquals("2002", code.code)
        assertEquals(CodeState.ACTIVE, code.state)
        assertEquals(Risk.DANGER, code.autoRisk)
        assertEquals("com.pri.pcbafeaturex.item.demo.DemoModeActivity", code.opens?.className)
        assertNull(report.problem)
    }

    @Test
    fun `screenoff killer has no codes`() {
        val report = report("com.pri.screenoff.killer", 150260130)
        assertEquals(emptyList(), report.codes)
        assertNull(report.problem)
    }

    private companion object {
        const val FACTORY_TEST = "com.pri.factorytest"
        val VIEW = setOf("8802", "114", "1688", "57398799", "8188", "28453", "8813", "8818", "35274774", "8807", "267934")
        val SETTINGS = setOf("8803", "8612", "8808", "43986", "43987", "272285", "8814")
        val DANGER = setOf("8804", "66", "11", "57395427", "86178617", "9915", "9913", "9914")
    }
}
