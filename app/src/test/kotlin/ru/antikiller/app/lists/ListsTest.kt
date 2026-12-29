package ru.antikiller.app.lists

import kotlinx.coroutines.runBlocking
import org.junit.Test
import ru.antikiller.analyzer.Localized
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ListsTest {
    private val base = ListBase.parse(File("src/main/assets/killers/lists.json").readText())
    private val spec = base.lists.filterIsInstance<NameTypeSpec>().single()
    private val key = "system/pri_morning_kill_white"

    private fun setting(phone: FakeListsPhone) = NameTypeSetting(phone, 0, spec)

    // Формат «имя;тип#имя;тип»

    @Test
    fun `list of names and types survives reading and writing`() {
        for (value in listOf(
            "com.whatsapp.w4b;0#ru.oneme.app;0", "ru.oneme.app;0", "com.a;0#com.b:push;1#com.c;0", "com.gone.app;0#com.a;0", "com.a;2#com.b;0", "com.a;0;x#com.b;0", "",
        )) {
            val list = NameTypeList.parse(value)
            assertEquals(value, list.toString())
            assertTrue(list.isReadable, value)
            assertEquals(emptyList(), list.broken, value)
        }
        val list = NameTypeList.parse("com.a;0#com.b:push;1#com.c;0")
        assertEquals(listOf("com.a", "com.c"), list.packages)
        assertEquals(listOf("com.b:push"), list.processes)
    }

    @Test
    fun `other entries stay where they were`() {
        val list = NameTypeList.parse("com.a;0#com.b:push;1#com.gone.app;0#com.c;2")
        assertEquals("com.b:push;1#com.gone.app;0#com.c;2#com.new;0", list.with(listOf("com.new", "com.gone.app"), setOf("com.a")).toString())
        assertEquals("com.b:push;1#com.c;2", list.with(emptyList(), setOf("com.a", "com.gone.app")).toString())
        assertEquals("", NameTypeList.EMPTY.with(emptyList(), setOf("com.a")).toString())
        assertFailsWith<IllegalArgumentException> { list.with(listOf("com.a;1#x"), emptySet()) }
    }

    @Test
    fun `entry without a type makes the whole list useless and is repaired`() {
        // Записи без типа, пустые в начале и в середине: на них разбор механизма обрывается.
        for (value in listOf("com.a#com.b;0", "com.a;0#com.b", "com.a;#com.b;0", "#com.a;0#com.b;0", "com.a;0##com.b;0")) {
            val list = NameTypeList.parse(value)
            assertFalse(list.isReadable, value)
            assertEquals("com.a;0#com.b;0", list.with(emptyList(), emptySet()).toString(), value)
        }
        // Лишний разделитель в конце механизму не мешает, но в новый список не попадает.
        val trailing = NameTypeList.parse("com.a;0#")
        assertTrue(trailing.isReadable)
        assertEquals("com.a;0", trailing.toString())
    }

    @Test
    fun `meaningless entries are named and dropped`() {
        val list = NameTypeList.parse("com.a;0#1bad name;0#;0#???#com.b;0")
        assertEquals(listOf("1bad name;0", ";0", "???"), list.broken)
        assertFalse(list.isReadable)
        val saved = list.with(emptyList(), emptySet())
        assertEquals("com.a;0#com.b;0", saved.toString())
        assertEquals(emptyList(), saved.broken)
    }

    // Настройка на телефоне

    @Test
    fun `without a setting the built-in list is selected and goes into the new one`() = runBlocking {
        val phone = FakeListsPhone()
        val before = setting(phone).read()
        assertTrue(before.isBuiltIn)
        assertFalse(before.isStored)
        assertEquals(spec.builtIn.toSet(), before.packages)

        val after = setting(phone).change(setOf("ru.oneme.app"), setOf("com.tencent.mm"))
        assertEquals((spec.builtIn - "com.tencent.mm" + "ru.oneme.app").joinToString("#") { "$it;0" }, phone.settings[key])
        assertEquals(spec.builtIn.toSet() - "com.tencent.mm" + "ru.oneme.app", after.packages)
        assertFalse(after.isBuiltIn)
        assertEquals(1, phone.changes.size)
        assertTrue(phone.changes.single().startsWith("settings put --user 0 system pri_morning_kill_white 'com.viber.voip;0#"))
    }

    @Test
    fun `file of the firmware adds to the built-in list`() = runBlocking {
        val phone = FakeListsPhone()
        phone.files["/system/etc/pre_morning_kill_list.xml"] = "<list><PackageFilterList>com.vendor.chat</PackageFilterList></list>"
        assertEquals(spec.builtIn.toSet() + "com.vendor.chat", setting(phone).read().packages)
        assertTrue("com.vendor.chat;0" in setting(phone).change(setOf("com.a"), emptySet()).let { phone.settings[key]!! })
    }

    @Test
    fun `nothing selected means the built-in list`() = runBlocking {
        val phone = FakeListsPhone().apply { settings[key] = "com.a;0" }
        val after = setting(phone).change(emptySet(), setOf("com.a"))
        assertNull(phone.settings[key])
        assertTrue(after.isBuiltIn)
        assertEquals("settings delete --user 0 system pri_morning_kill_white", phone.changes.single())

        // Процессы остаются, но приложений они не заменяют.
        phone.settings[key] = "com.a;0#com.b:push;1"
        val withProcess = setting(phone).change(emptySet(), setOf("com.a"))
        assertEquals("com.b:push;1", phone.settings[key])
        assertTrue(withProcess.isBuiltIn)
        assertEquals(listOf("com.b:push"), withProcess.processes)
    }

    @Test
    fun `setting is deleted on old Android too`() = runBlocking {
        val phone = FakeListsPhone().apply { settings[key] = "com.a;0"; hasUserInDelete = false }
        assertTrue(setting(phone).reset().isBuiltIn)
        assertEquals("settings delete system pri_morning_kill_white", phone.changes.last())

        // У другого пользователя без --user удалилась бы чужая настройка.
        phone.settings[key] = "com.a;0"
        assertFalse(NameTypeSetting(phone, 10, spec).reset().isBuiltIn)
        assertEquals("settings delete --user 10 system pri_morning_kill_white", phone.changes.last())
    }

    @Test
    fun `list changed by someone else meanwhile is not overwritten`() = runBlocking {
        val phone = FakeListsPhone().apply { settings[key] = "com.a;0" }
        setting(phone).read()
        phone.settings[key] = "com.a;0#com.other;0"
        setting(phone).change(setOf("com.b"), setOf("com.a"))
        assertEquals("com.other;0#com.b;0", phone.settings[key])
    }

    @Test
    fun `after a lost connection the list is read and the command is not repeated`() = runBlocking {
        val phone = FakeListsPhone().apply { settings[key] = "com.a;0"; losesConnection = true }
        assertEquals(setOf("com.a", "com.b"), setting(phone).change(setOf("com.b"), emptySet()).packages)
        assertEquals(1, phone.changes.size)
        assertTrue(setting(phone).reset().isBuiltIn)
    }

    @Test
    fun `refused write is not called a success`() {
        fun outcome(before: ListContent?, after: ListContent?, added: Set<String>, removed: Set<String>) = ListOutcome.of("x", before, after, added, removed)
        val builtIn = ListContent(setOf("com.b", "com.c"), isBuiltIn = true)
        // Своего списка не было, и прошивка не дала его записать.
        assertEquals(ListOutcome.NotSaved("x", setOf("com.a", "com.b")), outcome(builtIn, builtIn, setOf("com.a"), setOf("com.b")))
        assertEquals(ListOutcome.NotSaved("x", setOf("com.a")), outcome(builtIn, null, setOf("com.a"), emptySet()))
        assertEquals(ListOutcome.Saved("x", isBuiltIn = false), outcome(builtIn, ListContent(setOf("com.a", "com.c")), setOf("com.a"), setOf("com.b")))
        // Сняты все отметки: действует вшитый список, хотя снятое есть и в нём.
        assertEquals(ListOutcome.Saved("x", isBuiltIn = true), outcome(builtIn, builtIn, emptySet(), setOf("com.b", "com.c")))
        assertEquals(ListOutcome.NotSaved("x", setOf("com.a")), outcome(ListContent(setOf("com.a")), ListContent(setOf("com.a")), emptySet(), setOf("com.a")))
        // Приложение уже разрешила прошивка.
        assertEquals(ListOutcome.Saved("x", isBuiltIn = false), outcome(ListContent(emptySet()), ListContent(emptySet(), fixed = setOf("com.f")), setOf("com.f"), emptySet()))
    }

    // Исключения батареи

    @Test
    fun `battery list tells the apps of the owner from the apps of the firmware`() {
        val content = BatteryList.parse("system-excidle,com.android.shell,2000\nsystem,com.vendor.push,10007\nuser,com.a,10100\nuser,com.vendor.push,10007\nsome text, 1\n")!!
        assertEquals(setOf("com.a"), content.packages)
        assertEquals(setOf("com.android.shell", "com.vendor.push"), content.fixed)
        assertNull(BatteryList.parse(""))
        assertNull(BatteryList.parse("Can't find service: deviceidle"))
    }

    @Test
    fun `battery exception is judged by the list and not by the answer`() = runBlocking {
        val phone = FakeListsPhone(setOf("com.a", "com.b")).apply { battery += "com.b" }
        val after = BatteryList(phone).change(setOf("com.a", "com.gone"), setOf("com.b"))!!
        assertEquals(setOf("com.a"), after.packages)
        assertEquals(listOf("dumpsys deviceidle whitelist +com.a +com.gone -com.b"), phone.changes)
        assertFailsWith<IllegalArgumentException> { BatteryList(phone).change(setOf("com.a; reboot"), emptySet()) }
        assertEquals(1, phone.changes.size)
    }

    @Test
    fun `background work is allowed and returned as it was`() = runBlocking {
        for (hasAny in listOf(true, false)) {
            val phone = FakeListsPhone().apply { hasAnyInBackground = hasAny; modes["com.a"] = "ignore" }
            val work = BackgroundWork(phone, 0)
            assertEquals("ignore", work.mode("com.a"))
            assertTrue(work.set("com.a", BackgroundWork.ALLOW))
            assertEquals(if (hasAny) BackgroundWork.ALLOW else BackgroundWork.DEFAULT, work.mode("com.a"))
            assertEquals(BackgroundWork.DEFAULT, work.mode("com.b"))
            assertTrue(work.set("com.a", "ignore"))
            val operation = if (hasAny) "RUN_ANY_IN_BACKGROUND" else "RUN_IN_BACKGROUND"
            assertEquals(listOf("allow", "ignore").map { "cmd appops set --user 0 com.a $operation $it" }, phone.changes)
        }
        assertEquals("ignore", BackgroundWork.parse("RUN_IN_BACKGROUND: ignore; time=+5s; rejectTime=1", "RUN_IN_BACKGROUND"))
        assertEquals("default", BackgroundWork.parse("Uid mode: RUN_IN_BACKGROUND: ignore", "RUN_IN_BACKGROUND"))
    }

    // Списки только для просмотра

    @Test
    fun `lists that can only be viewed`() = runBlocking {
        val phone = FakeListsPhone()
        val dump = base.lists.filterIsInstance<DumpSpec>().single { !it.isEditable }.copy(key = "AppWhitelist")
        val xml = base.lists.filterIsInstance<XmlSpec>().single()
        assertNull(DumpList(phone, dump).read())
        assertNull(XmlList(phone, xml).read())
        phone.dumps["dumpsys duraspeed config"] = "PlatformWhitelist: [com.android.phone]\nAppWhitelist:\n  com.whatsapp\nScreenOffClean: true"
        assertEquals(setOf("com.whatsapp"), DumpList(phone, dump).read()!!.packages)
        phone.dumps["dumpsys duraspeed config"] = "ScreenOffClean: true"
        assertNull(DumpList(phone, dump).read())
        phone.files[xml.file] = """
            <?xml version="1.0"?>
            <list><!-- <PackageFilterList>com.commented</PackageFilterList> -->
              <PackageFilterList> com.vendor.chat </PackageFilterList><PackageFilterList></PackageFilterList>
              <ProtectProcessList>com.vendor.chat:push</ProtectProcessList>
            </list>
        """.trimIndent()
        assertEquals(ListContent(setOf("com.vendor.chat"), processes = listOf("com.vendor.chat:push")), XmlList(phone, xml).read())
        assertEquals(emptyList(), phone.changes)
    }

    @Test
    fun `texts of the lists exist in both languages`() {
        val texts: List<Localized> = base.lists.flatMap { listOf(it.title, it.text) } + base.batteryNotes.map { it.text }
        texts.forEach { assertTrue(it.ru.isNotBlank() && it.en.isNotBlank() && it.ru != it.en || it.ru == it.en && it.en.none { char -> char in 'а'..'я' }, it.en) }
        assertTrue(base.screens.all { it.activity.contains('.') && !it.activity.startsWith(".") })
        assertEquals(base.screens.size, base.screens.distinct().size)
    }

    // Экран выбора

    private val apps = AppList(
        listOf(
            AppItem("com.whatsapp", "WhatsApp", false), AppItem("com.z", "Zebra", false), AppItem("com.a", "alpha", false),
            AppItem("com.vendor.push", "Push", true), AppItem("com.vendor.clock", "Clock", true), AppItem("com.overlay", "com.overlay", true, hasCode = false),
        ).associateBy { it.packageName },
        isComplete = true,
    )

    @Test
    fun `saved apps come first and the rest is sorted by name`() {
        val content = ListContent(setOf("com.z", "com.gone"), fixed = setOf("com.vendor.push"))
        val own = ListPage.build(content, apps, AppGroup.OWN, "", mapOf("com.a" to true, "com.z" to false))
        assertEquals(listOf("com.z" to false), own.saved.map { it.packageName to it.isChecked })
        // Отмеченное сейчас остаётся на своём месте.
        assertEquals(listOf("com.a" to true, "com.whatsapp" to false), own.others.map { it.packageName to it.isChecked })
        assertEquals(listOf("com.gone"), own.missing.map { it.packageName })
        assertFalse(own.missing.single().isInstalled)
        val system = ListPage.build(content, apps, AppGroup.SYSTEM, "", emptyMap())
        assertEquals(listOf(true to true), system.saved.map { it.isChecked to it.isFixed })
        assertEquals(listOf("com.vendor.clock"), system.others.map { it.packageName }, "накладку предлагать незачем")
        assertEquals(mapOf(AppGroup.OWN to 3, AppGroup.SYSTEM to 2), system.counts)
    }

    @Test
    fun `search looks at names and packages and counts both tabs`() {
        val content = ListContent(setOf("com.gone"))
        val page = ListPage.build(content, apps, AppGroup.OWN, " VENDOR ", emptyMap())
        assertTrue(page.isEmpty)
        assertEquals(2, page.counts[AppGroup.SYSTEM])
        assertEquals(listOf("com.whatsapp"), ListPage.build(content, apps, AppGroup.OWN, "whatsapp", emptyMap()).others.map { it.packageName })
        assertEquals(listOf("com.gone"), ListPage.build(content, apps, AppGroup.OWN, "gone", emptyMap()).missing.map { it.packageName })
    }

    @Test
    fun `viewed list shows only what is in it`() {
        val page = ListPage.build(ListContent(setOf("com.a", "com.vendor.push", "com.overlay", "com.gone")), apps, null, "", emptyMap())
        assertEquals(listOf("com.a", "com.overlay", "com.vendor.push"), page.saved.map { it.packageName })
        assertEquals(emptyList(), page.others)
        assertEquals(listOf("com.gone"), page.missing.map { it.packageName })
        val early = ListPage.build(ListContent(setOf("com.a", "com.gone")), apps.copy(isComplete = false), null, "", emptyMap())
        assertEquals(emptyList(), early.missing, "пока прочитано не всё, неизвестно, чего нет")
    }

    @Test
    fun `second tap undoes the change`() {
        val content = ListContent(setOf("com.a"), fixed = setOf("com.f"))
        val once = ListPage.toggled(content, emptyMap(), "com.a")
        assertEquals(mapOf("com.a" to false), once)
        assertEquals(emptyMap(), ListPage.toggled(content, once, "com.a"))
        assertEquals(mapOf("com.a" to false, "com.b" to true), ListPage.toggled(content, once, "com.b"))
        assertEquals(once, ListPage.toggled(content, once, "com.f"))
    }

    @Test
    fun `marks of the firmware for absent apps are not shown`() {
        val page = ListPage.build(ListContent(setOf("com.gone"), fixed = setOf("com.vendor.gone", "com.a")), apps, AppGroup.OWN, "", emptyMap())
        assertEquals(listOf("com.gone"), page.missing.map { it.packageName })
        assertEquals(listOf("com.a"), page.saved.map { it.packageName })
    }
}
