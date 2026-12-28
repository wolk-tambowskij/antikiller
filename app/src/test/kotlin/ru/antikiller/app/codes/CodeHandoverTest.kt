package ru.antikiller.app.codes

import org.junit.Test
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.codes.CodeEntry
import ru.antikiller.analyzer.codes.CodeIntent
import ru.antikiller.analyzer.codes.CodeSource
import ru.antikiller.analyzer.codes.DialString
import ru.antikiller.analyzer.codes.FoundCode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CodeHandoverTest {

    private class Platform(var hasPhoneApp: Boolean = true) : CodeHandover.Platform {
        val sent = ArrayList<String>()
        override fun run(entry: CodeEntry): Boolean {
            val way = entry.dial?.text?.takeIf { hasPhoneApp } ?: entry.found.opens?.className ?: return false
            return sent.add("run $way")
        }
        override fun copy(text: String) { sent += "copy $text" }
    }

    private val platform = Platform()
    private val handover = CodeHandover(platform)

    private fun entry(risk: Risk, code: String = "9914", dial: String? = "*#*#$code#*#*") =
        CodeEntry(FoundCode("com.example", 1, code, CodeSource.DECLARED), dial?.let { DialString(it, true) }, null, risk)

    @Test
    fun `harmless code goes out whole and at once`() {
        val entry = entry(Risk.VIEW, "8802")
        assertEquals(HandoverResult.DONE, handover.send(entry, HandoverWay.RUN))
        assertEquals(HandoverResult.DONE, handover.send(entry, HandoverWay.CLIPBOARD))
        assertEquals(listOf("run *#*#8802#*#*", "copy *#*#8802#*#*"), platform.sent)
    }

    @Test
    fun `risky code is neither run nor copied without consent`() {
        for (risk in listOf(Risk.DANGER, Risk.CHANGES_SETTINGS, Risk.UNVERIFIED)) for (way in HandoverWay.entries) {
            assertEquals(HandoverResult.CONSENT_NEEDED, handover.send(entry(risk), way), "$risk $way")
        }
        assertTrue(platform.sent.isEmpty())
    }

    @Test
    fun `one consent is one handover`() {
        val entry = entry(Risk.DANGER)
        val consent = RiskConsent.givenByOwner(entry, HandoverWay.RUN)
        assertEquals(HandoverResult.DONE, handover.send(entry, HandoverWay.RUN, consent))
        assertEquals(HandoverResult.CONSENT_NEEDED, handover.send(entry, HandoverWay.RUN, consent))
        assertEquals(1, platform.sent.size)
    }

    @Test
    fun `consent does not fit another code, way or risk`() {
        val entry = entry(Risk.UNVERIFIED)
        fun consent() = RiskConsent.givenByOwner(entry, HandoverWay.CLIPBOARD)
        assertEquals(HandoverResult.CONSENT_NEEDED, handover.send(entry, HandoverWay.RUN, consent()))
        assertEquals(HandoverResult.CONSENT_NEEDED, handover.send(entry(Risk.UNVERIFIED, "11"), HandoverWay.CLIPBOARD, consent()))
        assertEquals(HandoverResult.CONSENT_NEEDED, handover.send(entry(Risk.DANGER), HandoverWay.CLIPBOARD, consent()))
        assertTrue(platform.sent.isEmpty())
    }

    @Test
    fun `screen opens without a dial format, but not without consent`() {
        val found = FoundCode("com.example", 1, "9914", CodeSource.HIDDEN, opens = CodeIntent("com.example", "com.example.Info"))
        val entry = CodeEntry(found, dial = null, known = null, risk = Risk.UNVERIFIED)
        assertEquals(HandoverResult.CONSENT_NEEDED, handover.send(entry, HandoverWay.RUN))
        assertEquals(HandoverResult.NO_FORMAT, handover.send(entry, HandoverWay.CLIPBOARD))
        assertTrue(platform.sent.isEmpty())
        assertEquals(HandoverResult.DONE, handover.send(entry, HandoverWay.RUN, RiskConsent.givenByOwner(entry, HandoverWay.RUN)))
        assertEquals(listOf("run com.example.Info"), platform.sent)
    }

    @Test
    fun `unknown dial format and missing phone app are reported`() {
        assertEquals(HandoverResult.NO_FORMAT, handover.send(entry(Risk.VIEW, dial = null), HandoverWay.RUN))
        platform.hasPhoneApp = false
        assertEquals(HandoverResult.NO_PHONE_APP, handover.send(entry(Risk.VIEW), HandoverWay.RUN))
        assertEquals(HandoverResult.DONE, handover.send(entry(Risk.VIEW), HandoverWay.CLIPBOARD))
    }
}
