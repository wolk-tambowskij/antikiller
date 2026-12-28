package ru.antikiller.app.report

import org.junit.Test
import kotlin.test.assertEquals

class PrivacyTest {
    private val privacy = Privacy(setOf("com.whatsapp", "ru.oneme.app"), "[own]")

    @Test
    fun `apps of the owner are hidden wherever they are named`() {
        assertEquals("[own];0#com.android.settings;0", privacy.clean("com.whatsapp;0#com.android.settings;0"))
        assertEquals("AppWhitelist: [[own], com.vendor.push]", privacy.clean("AppWhitelist: [ru.oneme.app, com.vendor.push]"))
        assertEquals("[own]/[own]", privacy.clean("com.whatsapp/com.whatsapp.push.Service"))
        assertEquals("[own]:push", privacy.clean("com.whatsapp:push"))
        // Похожее имя это другое приложение.
        assertEquals("com.whatsappx com.what", privacy.clean("com.whatsappx com.what"))
    }

    @Test
    fun `addresses and long numbers are hidden`() {
        assertEquals("mail …, mac …, imei …", privacy.clean("mail some.one+x@mail.example.com, mac 02:00:5e:10:00:FF, imei 356938035643809"))
        assertEquals("time 1798493038551, build 20260715.184501, code *#*#947322243#*#*", privacy.clean("time 1798493038551, build 20260715.184501, code *#*#947322243#*#*"))
    }
}
