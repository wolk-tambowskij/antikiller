package ru.antikiller.analyzer.codes

import org.junit.Test
import kotlin.test.assertEquals

class ReceiverTableTest {

    @Test
    fun `receivers and codes from dumpsys`() {
        val table = ReceiverTable()
        OUTPUT.lineSequence().forEach(table::add)
        val receivers = table.secretCodeReceivers()
        assertEquals(
            mapOf(
                "com.android.providers.calendar.CalendarDebugReceiver" to listOf("225"),
                "com.android.incallui.answer.impl.hint.PawSecretCodeListener" to emptyList(),
                "com.google.android.gms.chimera.GmsIntentOperationService" to listOf("2884936", "947322243"),
            ),
            receivers.associate { it.className to it.hosts },
        )
        assertEquals("com.android.dialer", receivers[1].packageName)
        assertEquals(listOf("android.provider.Telephony.SECRET_CODE"), receivers[0].actions)
    }

    private companion object {
        /** Начало снято с эмулятора Android 8.0, приёмник с двумя кодами добавлен по тому же образцу. */
        val OUTPUT = """
Receiver Resolver Table:
  Schemes:
      android_secret_code:
        133ee9 com.android.providers.calendar/.CalendarDebugReceiver filter 77b8722
          Action: "android.provider.Telephony.SECRET_CODE"
          Scheme: "android_secret_code"
          Authority: "225": -1
        692f76e com.android.dialer/com.android.incallui.answer.impl.hint.PawSecretCodeListener filter cced7eb
          Action: "android.provider.Telephony.SECRET_CODE"
          Scheme: "android_secret_code"
        5a1 com.google.android.gms/.chimera.GmsIntentOperationService filter 1f
          Action: "android.provider.Telephony.SECRET_CODE"
          Scheme: "android_secret_code"
          Authority: "2884936": -1
          Authority: "947322243": -1
      package:
        f7b1c7a com.android.documentsui/.PackageReceiver filter ac99697
          Action: "android.intent.action.PACKAGE_FULLY_REMOVED"
          Action: "android.intent.action.PACKAGE_DATA_CLEARED"
          Scheme: "package"

  Non-Data Actions:
      android.provider.Telephony.SECRET_CODE:
        133ee9 com.android.providers.calendar/.CalendarDebugReceiver filter 77b8722
          Action: "android.provider.Telephony.SECRET_CODE"
          Authority: "225": -1
        """.trimIndent()
    }
}
