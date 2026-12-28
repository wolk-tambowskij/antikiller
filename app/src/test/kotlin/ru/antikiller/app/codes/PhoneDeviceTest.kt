package ru.antikiller.app.codes

import org.junit.Test
import kotlin.test.assertEquals

class PhoneDeviceTest {
    @Test
    fun `getprop output`() {
        val output = "[ro.odm.cust]: [pcba-sea]\r\n[ro.empty]: []\n[ro.odd]: [a]: [b]]\nmultiline tail\n"
        assertEquals(mapOf("ro.odm.cust" to "pcba-sea", "ro.empty" to "", "ro.odd" to "a]: [b]"), PhoneDevice.parse(output))
    }
}
