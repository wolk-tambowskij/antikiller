package ru.antikiller.app.lists

import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Списки, которые хранят службы, операции и чужие настройки. */
class VendorListsTest {
    private val base = ListBase.parse(File("src/main/assets/killers/lists.json").readText())
    private val dura = base.lists.filterIsInstance<DumpSpec>().single { it.isEditable }

    private fun dura(phone: FakeDuraSpeed, mine: Set<String> = emptySet(), call: String? = FakeDuraSpeed.CALL) = ServiceList(phone, dura, dura.write!!, call, mine)

    // DuraSpeed

    @Test
    fun `whole list is passed to the service with what was already there`() = runBlocking {
        val phone = FakeDuraSpeed()
        val before = dura(phone).read()!!
        assertEquals(setOf("com.google.android.dialer"), before.packages)
        assertEquals(setOf("com.android.phone", "com.vendor.gone"), before.fixed)

        val after = dura(phone).change(setOf("com.whatsapp", "ru.oneme.app"), emptySet())!!
        assertEquals(setOf("com.google.android.dialer", "com.whatsapp", "ru.oneme.app"), after.packages)
        assertEquals(listOf("call com.google.android.dialer com.whatsapp ru.oneme.app"), phone.changes)
        assertEquals(setOf("com.google.android.dialer", "ru.oneme.app"), dura(phone).change(emptySet(), setOf("com.whatsapp"))!!.packages)
        assertFailsWith<IllegalArgumentException> { dura(phone).change(setOf("com.a; reboot"), emptySet()) }
        assertEquals(2, phone.changes.size)

        phone.apps += "android"
        dura(phone).change(setOf("com.b"), emptySet())
        assertEquals("call com.google.android.dialer ru.oneme.app android com.b", phone.changes.last(), "имя без точки тоже остаётся в списке")
    }

    @Test
    fun `closed method is replaced with the command that adds`() = runBlocking {
        val phone = FakeDuraSpeed(hasMethod = false)
        val after = dura(phone).change(setOf("com.whatsapp"), emptySet())!!
        assertEquals(setOf("com.google.android.dialer", "com.whatsapp"), after.packages)
        assertEquals("dumpsys duraspeed addwhitelist com.whatsapp", phone.changes.last())
        // Убирать команда не умеет: отметка остаётся, и об этом говорится прямо.
        val stuck = dura(phone).change(emptySet(), setOf("com.whatsapp"))
        assertEquals(ListOutcome.NotSaved(dura.id, setOf("com.whatsapp")), ListOutcome.of(dura.id, after, stuck, emptySet(), setOf("com.whatsapp")))
        assertEquals(3, phone.changes.size)
    }

    @Test
    fun `without the code of the service only the command is left`() = runBlocking {
        val phone = FakeDuraSpeed()
        assertEquals(setOf("com.google.android.dialer", "com.a"), dura(phone, call = null).change(setOf("com.a"), emptySet())!!.packages)
        assertEquals(listOf("dumpsys duraspeed addwhitelist com.a"), phone.changes)
    }

    @Test
    fun `app added to the system list is still a mark of the owner`() = runBlocking {
        val phone = FakeDuraSpeed(hasMethod = false, addsToSystem = true)
        val after = dura(phone).change(setOf("com.whatsapp"), emptySet())!!
        assertEquals(setOf("com.google.android.dialer", "com.whatsapp"), after.packages)
        assertEquals(after, dura(phone, mine = setOf("com.whatsapp")).read())
        assertTrue("com.whatsapp" in dura(phone).read()!!.fixed, "без памяти о правках отличить их нечем")
    }

    @Test
    fun `refusal and a lost connection are judged by the list`() = runBlocking {
        val deaf = FakeDuraSpeed(hasMethod = false, hasCommand = false)
        val same = dura(deaf).change(setOf("com.a"), emptySet())
        assertEquals(ListOutcome.NotSaved(dura.id, setOf("com.a")), ListOutcome.of(dura.id, null, same, setOf("com.a"), emptySet()))

        val shaky = FakeDuraSpeed().apply { losesConnection = true }
        assertTrue("com.a" in dura(shaky).change(setOf("com.a"), emptySet())!!.packages)
        assertEquals(1, shaky.changes.size, "команда не повторяется")
    }

    // Память о правках

    @Test
    fun `last word about an app wins`() {
        val edits = ListEdits().then(setOf("com.a", "com.b"), setOf("com.c")).then(setOf("com.c"), setOf("com.a"))
        assertEquals(ListEdits(setOf("com.b", "com.c"), setOf("com.a")), edits)
        assertEquals(ListEdits(setOf("com.c")), edits - ListEdits(setOf("com.b"), setOf("com.a")))
        assertTrue((edits - edits).isEmpty)
        assertEquals(emptyMap(), ListMemory().withEdits("x", edits).withEdits("x", ListEdits()).edits)
    }

    @Test
    fun `reset marks are found and uninstalled apps are not`() {
        val edits = ListEdits(added = setOf("com.a", "com.b", "com.gone", "com.f"), removed = setOf("com.c", "com.d"))
        val content = ListContent(setOf("com.b", "com.c"), fixed = setOf("com.f"))
        assertEquals(ListEdits(setOf("com.a"), setOf("com.c")), edits.lostIn(content) { it != "com.gone" })
        assertTrue(edits.lostIn(ListContent(setOf("com.a", "com.b", "com.f"))) { it != "com.gone" }.isEmpty)
    }

    // Операции

    private class Modes(private val phone: FakeListsPhone, private val known: Set<String>) : AppModes {
        val old = AppMode(PhoneModes.DEFAULT, 28)
        val apps = mapOf("com.new" to AppMode(PhoneModes.DEFAULT, 35), "com.old" to old, "com.vendor.part" to old.copy(isOpenable = false))

        override fun read(operation: String) =
            if (operation !in known) null else apps.mapValues { (name, app) -> phone.modes["$operation $name"]?.let { app.copy(mode = it) } ?: app }
    }

    @Test
    fun `apps for old Android are not paused until told otherwise`() = runBlocking {
        val spec = base.lists.filterIsInstance<AppOpSpec>().single { it.isForUid }
        val phone = FakeListsPhone()
        val list = AppOpList(phone, 0, spec, Modes(phone, setOf(spec.operation)))
        assertEquals(setOf("com.old"), list.read()!!.packages)
        assertEquals(setOf("com.new"), list.change(setOf("com.new"), setOf("com.old"))!!.packages)
        assertEquals(
            listOf("--uid com.new AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore", "--uid com.old AUTO_REVOKE_PERMISSIONS_IF_UNUSED allow").map { "cmd appops set --user 0 $it" },
            phone.changes,
        )
    }

    @Test
    fun `autostart changes the operation and its copy on the screen`() = runBlocking {
        val spec = base.lists.filterIsInstance<AppOpSpec>().single { !it.isForUid }
        val phone = FakeListsPhone()
        // До Android 10 о чужих приложениях отвечает только команда.
        phone.dumps["cmd appops query-op --user 0 10008 allow"] = "com.new\n"
        assertEquals(setOf("com.new"), AppOpList(phone, 0, spec, Modes(phone, emptySet())).read()!!.packages)
        phone.dumps["cmd appops query-op --user 0 10008 allow"] = "No operations.\n"
        assertEquals(emptySet(), AppOpList(phone, 0, spec, Modes(phone, emptySet())).read()!!.packages)
        phone.dumps.clear()
        assertNull(AppOpList(phone, 0, spec, Modes(phone, emptySet())).read())

        val both = AppOpList(phone, 0, spec, Modes(phone, setOf("10008", "10053")))
        assertEquals(emptySet(), both.read()!!.packages)
        assertEquals(setOf("com.new"), both.change(setOf("com.new"), emptySet())!!.packages)
        assertEquals(listOf("cmd appops set --user 0 com.new 10008 allow", "cmd appops set --user 0 com.new 10053 allow"), phone.changes)

        phone.changes.clear()
        assertEquals(emptySet(), AppOpList(phone, 0, spec, Modes(phone, setOf("10008"))).change(emptySet(), setOf("com.new"))!!.packages)
        assertEquals(listOf("cmd appops set --user 0 com.new 10008 ignore"), phone.changes)
        assertFailsWith<IllegalArgumentException> { both.change(setOf("a b"), emptySet()) }
        Unit
    }

    // Имена через запятую

    @Test
    fun `list with commas keeps entries of others`() = runBlocking {
        val spec = base.lists.filterIsInstance<NamesSpec>().single()
        val key = "system/MILLET_NO_RESTRICT_APP"
        val phone = FakeListsPhone()
        val list = NamesSetting(phone, 0, spec)
        assertNull(list.read(), "без настройки списка нет")
        assertNull(list.change(setOf("com.a"), emptySet()))
        assertEquals(emptyList(), phone.changes)

        phone.settings[key] = "com.a, com.b,*strange*"
        assertEquals(ListContent(setOf("com.a", "com.b"), processes = listOf("*strange*"), isStored = true), list.read())
        assertEquals(setOf("com.b", "com.c"), list.change(setOf("com.c"), setOf("com.a"))!!.packages)
        assertEquals("com.b,*strange*,com.c", phone.settings[key])

        phone.settings[key] = "com.a"
        assertEquals(emptySet(), list.change(emptySet(), setOf("com.a"))!!.packages, "пустой список это тоже список")
        assertEquals("", phone.settings[key])
    }

    // Файл со списками

    private val battery = PhoneList(null, ListContent(setOf("com.whatsapp", "com.a"), fixed = setOf("com.f")))
    private val speed = PhoneList(dura, ListContent(setOf("com.b")), lost = ListEdits(added = setOf("com.lost"), removed = setOf("com.b")))
    private val night = PhoneList(base.lists.filterIsInstance<NameTypeSpec>().single(), ListContent(setOf("com.viber.voip"), isBuiltIn = true))
    private val view = PhoneList(base.lists.filterIsInstance<XmlSpec>().single(), ListContent(setOf("com.c")))

    private fun backup(vararg lists: PhoneList) = ListBackup.of(lists.toList(), "Maker Model", "2026-12-29 12:00") { "Название ${it.id}" }

    @Test
    fun `file holds what the owner selected and survives reading`() {
        val backup = backup(battery, speed, night, view)
        assertEquals(listOf("battery" to listOf("com.a", "com.whatsapp"), dura.id to listOf("com.lost")), backup.lists.map { it.id to it.packages })
        val text = backup.toString()
        assertEquals(backup, ListBackup.parse(text))
        assertEquals(backup, ListBackup.parse("\uFEFF$text"))
        assertTrue("Название battery" in text && "com.f" !in text)
        // Механизм выключен и список не показывает, но отметки владельца в файл попадают.
        val off = speed.copy(content = ListContent(emptySet()), isOff = true)
        assertFalse(off.isEditable)
        assertEquals(listOf("com.lost"), backup(off).lists.single().packages)
        assertEquals(listOf("com.lost"), backup(off.copy(content = null)).lists.single().packages)
        assertTrue(backup(off.copy(content = null, lost = ListEdits())).lists.isEmpty(), "непрочитанный список в файл не идёт")
        assertEquals(listOf(dura.id), RestorePlan.of(backup, listOf(off)) { true }.absent.map { it.id }.filter { it == dura.id })
    }

    @Test
    fun `other files and names that are not names are refused`() {
        for (text in listOf("", "{}", "[]", "hello", """{"lists":[]}""", backup(battery).copy(format = 2).toString(), backup(battery).toString().dropLast(9))) assertNull(ListBackup.parse(text), text)
        val odd = backup(battery).let { it.copy(lists = listOf(SavedList("battery", "x", listOf("com.a", "com.a", "com.b; reboot", "'", "com.c")), SavedList("battery", "y", listOf("com.d")))) }
        assertEquals(listOf(listOf("com.a", "com.c")), ListBackup.parse(odd.toString())!!.lists.map { it.packages })
    }

    @Test
    fun `restoring adds and removes only on request`() {
        val file = backup(battery, speed)
        val phone = listOf(battery.copy(content = ListContent(setOf("com.a", "com.z"), fixed = setOf("com.f"))), night)
        val plan = RestorePlan.of(file, phone) { it != "com.whatsapp" }
        assertEquals(listOf(ListPlan("battery", add = emptySet(), extra = setOf("com.z"), missing = setOf("com.whatsapp"))), plan.lists)
        assertEquals(listOf(dura.id), plan.absent.map { it.id })
        assertEquals(emptyMap(), plan.edits(isExact = false))
        assertEquals(mapOf("battery" to ListEdits(removed = setOf("com.z"))), plan.edits(isExact = true))

        val all = RestorePlan.of(file, listOf(battery.copy(content = ListContent(emptySet())), speed.copy(content = null))) { true }
        assertEquals(mapOf("battery" to ListEdits(added = setOf("com.a", "com.whatsapp"))), all.edits(isExact = true))
        assertEquals(listOf(dura.id), all.absent.map { it.id }, "непрочитанный список восстановить нельзя")
    }

    @Test
    fun `every known format can be edited except files and plain output`() {
        assertEquals(setOf("pre_morning_kill_list", "duraspeed_platform"), base.lists.filterNot { it.isEditable }.map { it.id }.toSet())
        assertFalse(base.lists.any { it.isForgetful && !it.isEditable })
        assertEquals(setOf("pri_morning_kill_white", "MILLET_NO_RESTRICT_APP"), base.lists.mapNotNull { it.setting?.key }.toSet())
    }
}
