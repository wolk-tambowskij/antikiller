package ru.antikiller.app

import ru.antikiller.app.connection.FirmwareHints
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FirmwareHintsTest {
    private val hints = FirmwareHints.parse(File("src/main/assets/${FirmwareHints.ASSET}").readText())

    @Test
    fun `every hint is complete in both languages`() {
        assertTrue(hints.hints.isNotEmpty())
        hints.hints.forEach { hint ->
            assertTrue(hint.ru.isNotBlank() && hint.en.isNotBlank())
            assertTrue(hint.brands.isNotEmpty() && hint.brands.all { it == it.lowercase() })
        }
        val brands = hints.hints.flatMap { it.brands }
        assertEquals(brands.distinct(), brands)
    }

    @Test
    fun `brand is matched regardless of case, unknown brand is fine`() {
        assertNotNull(hints.find(brand = "POCO", manufacturer = "Xiaomi"))
        assertEquals("en", hints.find("OnePlus", "OnePlus")?.let { if (it.text("de") == it.en) "en" else "ru" })
        assertNull(hints.find("RugOne", "RugOne"))
    }
}
