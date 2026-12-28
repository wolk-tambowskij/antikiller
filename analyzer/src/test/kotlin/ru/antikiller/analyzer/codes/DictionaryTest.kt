package ru.antikiller.analyzer.codes

import org.junit.Test
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.codesAsset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DictionaryTest {

    private val dictionary = codesAsset("dictionary.json") { CodeDictionary.parse(it) }
    private val formats = codesAsset("formats.json") { DialFormats.parse(it) }

    private fun code(code: String, packageName: String = "com.example", source: CodeSource = CodeSource.HIDDEN, action: String? = STANDARD, risk: Risk = Risk.VIEW) =
        FoundCode(packageName, 1, code, source, action = action, autoRisk = risk)

    private fun build(vararg codes: FoundCode, hasTelephony: Boolean = true) =
        CodeCatalog.build(listOf(PackageReport("com.example", 1, codes.toList())), dictionary, formats, hasTelephony)

    @Test
    fun `dictionary is complete`() {
        val keys = dictionary.all.flatMap { entry -> entry.codes.map { entry.packageName to it } }
        assertEquals(keys.size, keys.toSet().size, "повторы")
        for (entry in dictionary.all) {
            for (text in listOfNotNull(entry.name, entry.description, entry.warning)) {
                assertTrue(text.ru.isNotBlank() && text.en.isNotBlank(), "${entry.codes}")
                assertFalse(text.en.any { it in 'а'..'я' }, "русский текст в английском: ${text.en}")
                assertTrue(text.ru.any { it in 'а'..'я' } || text.ru == text.en, "нет перевода: ${text.ru}")
            }
            // Перед опасным кодом владелец должен прочитать, что случится с данными.
            if (entry.risk >= Risk.CHANGES_SETTINGS) assertNotNull(entry.warning, "нет предупреждения для ${entry.codes}")
        }
    }

    @Test
    fun `dial format depends on the action`() {
        assertEquals("*#*#8802#*#*", build(code("8802")).last().dial?.text)
        val samsung = build(code("0808", action = "com.samsung.android.action.SECRET_CODE")).last().dial
        assertEquals("*#0808#" to false, samsung?.text to samsung?.isConfirmed)
        assertNull(build(code("1", action = "com.vendor.SECRET_CODE")).last().dial)
        assertEquals("*#899#", build(code("*#899#", source = CodeSource.DIALER, action = null)).last().dial?.text)
    }

    @Test
    fun `standard codes are always present and never doubled`() {
        val empty = build()
        assertEquals(listOf("*#06#", "*#07#"), empty.map { it.found.code })
        assertTrue(empty.all { it.risk == Risk.VIEW && it.found.source == CodeSource.STANDARD })
        assertEquals(listOf(false, true), empty.map { it.mayBeUnsupported })

        val inDialer = build(
            code("*#06#", "com.android.dialer", CodeSource.DIALER, null),
            code("*#07#", "com.android.dialer", CodeSource.DIALER, null),
            code("*#899#", "com.android.dialer", CodeSource.DIALER, null),
            code("*#899#", "com.android.phone", CodeSource.DIALER, null),
        )
        assertEquals(listOf("*#06#", "*#07#", "*#899#"), inDialer.map { it.found.code })
        assertTrue(inDialer.none { it.mayBeUnsupported })

        val other = build(
            code("*#07#", "com.android.dialer", CodeSource.DIALER, null).copy(state = CodeState.OTHER_VARIANT),
            code("*#87#", "com.android.dialer", CodeSource.DIALER, null).copy(state = CodeState.OTHER_VARIANT),
            code("*#87#", "com.android.phone", CodeSource.DIALER, null),
        )
        assertTrue(other.single { it.found.code == "*#07#" }.mayBeUnsupported, "литерал для чужих телефонов ничего не доказывает")
        assertEquals(CodeState.ACTIVE, other.single { it.found.code == "*#87#" }.found.state)

        assertEquals(emptyList(), build(hasTelephony = false))
    }

    @Test
    fun `same code in different apps stays in both`() {
        val entries = build(code("727", "com.android.phone"), code("727", "com.pri.factorytest"), hasTelephony = false)
        assertEquals(listOf("com.android.phone", "com.pri.factorytest"), entries.map { it.found.packageName })
    }

    @Test
    fun `without a checked version the stricter risk wins`() {
        val calendar = "com.android.providers.calendar"
        assertEquals(Risk.VIEW, build(code("225", calendar, risk = Risk.VIEW)).last().risk)
        assertEquals(Risk.DANGER, build(code("225", calendar, risk = Risk.DANGER)).last().risk)
        assertEquals(Risk.UNVERIFIED, build(code("727", "com.android.phone", risk = Risk.VIEW)).last().risk)
        assertEquals(Risk.CHANGES_SETTINGS, build(code("55", risk = Risk.CHANGES_SETTINGS)).last().risk)
    }

    @Test
    fun `operator requests are not secret codes`() {
        val operator = listOf("*#21#", "*#61#", "*#62#", "*#67#", "*#43#", "*#30#", "*#31#", "*#33#", "*#002#", "*#21*11#", "*#331#")
        for (text in operator) assertFalse(LiteralSearch.isSecretLiteral(text), text)
        for (text in listOf("*#06#", "*#07#", "*#899#", "*#0*#", "*#1234#", "*#36446337#")) assertTrue(LiteralSearch.isSecretLiteral(text), text)
        for (text in listOf("*#*#", "##", "*##", "*#*#8802#*#*", "8802", "*21#")) assertFalse(LiteralSearch.isSecretLiteral(text), text)
    }

    private companion object {
        const val STANDARD = "android.provider.Telephony.SECRET_CODE"
    }
}
