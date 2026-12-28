package ru.antikiller.analyzer.codes

import org.junit.Test
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.FakeDevice
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.TestApp
import ru.antikiller.analyzer.apk.DexClasses
import java.util.concurrent.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Приёмы, которыми прошивки сравнивают код. Программы написаны здесь же, чужих файлов не нужно. */
class HiddenCodesTest {

    private val open = """
        new-instance v5, Landroid/content/Intent;
        const-class v6, Lcom/example/Info;
        invoke-direct {v5, p1, v6}, Landroid/content/Intent;-><init>(Landroid/content/Context;Ljava/lang/Class;)V
        invoke-virtual {p1, v5}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V
    """.trimIndent()

    private val info = arrayOf("Info", "Landroid/app/Activity;")

    private fun app() = TestApp().receiver("Codes").activity("Info").type(info[0], info[1])

    private fun PackageReport.states() = codes.associate { it.code to it.state }

    private fun property(name: String, value: String) = """
        const-string v1, "$name"
        invoke-static {v1}, Landroid/os/SystemProperties;->get(Ljava/lang/String;)Ljava/lang/String;
        move-result-object v1
        const-string v2, "$value"
        invoke-virtual {v2, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
        move-result v1
    """.trimIndent()

    @Test
    fun `plain comparison, only compared numbers count`() {
        val report = app().secretReceiver(
            "Codes",
            """
            const-string v3, "31337"
            const-string v4, "tag"
            invoke-static {v4, v3}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I
            const-string v1, "4242"
            invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            $open
            :end
            """,
        ).analyze()
        assertEquals(mapOf("4242" to CodeState.ACTIVE), report.states())
        assertEquals(Risk.VIEW, report.codes.single().autoRisk)
        assertEquals("com.example.Info", report.codes.single().targets.single().className)
        assertNull(report.problem)
    }

    /** Код `4242` с действием [body]; набранный код лежит в `v0`. */
    private fun opens(vararg body: String, device: FakeDevice = FakeDevice(), app: TestApp = app()) = app.secretReceiver(
        "Codes",
        """
        const-string v1, "4242"
        invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
        move-result v1
        if-eqz v1, :end
        ${body.joinToString("\n")}
        :end
        """,
    ).analyze(device).codes.single().opens

    private val putCode = """
        const-string v1, "code"
        invoke-virtual {v5, v1, v0}, Landroid/content/Intent;->putExtra(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;
    """.trimIndent()

    @Test
    fun `a code that only opens a screen gives the whole intent`() {
        val typed = """
            const-string v1, "flag"
            const/4 v2, 0x1
            invoke-virtual {v5, v1, v2}, Landroid/content/Intent;->putExtra(Ljava/lang/String;Z)Landroid/content/Intent;
            const-string v1, "count"
            invoke-virtual {v5, v1, v2}, Landroid/content/Intent;->putExtra(Ljava/lang/String;I)Landroid/content/Intent;
            const/high16 v2, 0x10000000
            invoke-virtual {v5, v2}, Landroid/content/Intent;->setFlags(I)Landroid/content/Intent;
        """.trimIndent()
        val (create, start) = open.lines().chunked(3).map { it.joinToString("\n") }
        val expected = CodeIntent(
            "com.example", "com.example.Info", flags = 0x10000000,
            extras = listOf(
                CodeExtra("code", ExtraKind.TEXT, "4242"), CodeExtra("flag", ExtraKind.BOOLEAN, "true"), CodeExtra("count", ExtraKind.INT, "1"),
            ),
        )
        assertEquals(expected, opens(create, putCode, typed, start))
        assertEquals(CodeIntent("com.example", "com.example.Info"), opens(open))

        // Что делает сам экран, получив код, повторится, когда его откроют.
        val screen = TestApp().receiver("Codes").activity("Info").type(
            "Info", "Landroid/app/Activity;",
            """
            .method public onCreate(Landroid/os/Bundle;)V
                .registers 4
                const-string v0, "sys.test"
                const-string v1, "1"
                invoke-static {v0, v1}, Landroid/os/SystemProperties;->set(Ljava/lang/String;Ljava/lang/String;)V
                return-void
            .end method
            """,
        )
        assertEquals("com.example.Info", opens(create, putCode, start, app = screen)?.className)
    }

    @Test
    fun `a code that does more than open a known screen gives no intent`() {
        val (create, start) = open.lines().chunked(3).map { it.joinToString("\n") }
        val sets = """
            const-string v1, "sys.test"
            invoke-static {v1, v1}, Landroid/os/SystemProperties;->set(Ljava/lang/String;Ljava/lang/String;)V
        """.trimIndent()
        val saves = """
            const/4 v1, 0x0
            invoke-interface {v1}, Landroid/content/SharedPreferences${'$'}Editor;->apply()V
        """.trimIndent()
        val unknownExtra = """
            const-string v1, "time"
            invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J
            move-result-wide v2
            invoke-virtual {v5, v1, v2, v3}, Landroid/content/Intent;->putExtra(Ljava/lang/String;J)Landroid/content/Intent;
        """.trimIndent()
        assertNull(opens(sets, open), "меняет свойство")
        assertNull(opens(saves, open), "записывает свои данные")
        assertNull(opens(create, unknownExtra, start), "значение неизвестно")
        assertNull(opens(open, "invoke-virtual {p1, v5}, Landroid/content/Context;->startService(Landroid/content/Intent;)Landroid/content/ComponentName;"))

        val otherVariant = app().secretReceiver(
            "Codes",
            """
            ${property("ro.vendor", "acme")}
            if-eqz v1, :end
            const-string v1, "4242"
            invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            $open
            :end
            """,
        )
        assertNull(otherVariant.analyze().codes.single().opens, "код здесь не действует")
        assertEquals("com.example.Info", otherVariant.analyze(FakeDevice(mapOf("ro.vendor" to "acme"))).codes.single().opens?.className)
    }

    @Test
    fun `switch over string hash with an obfuscated comparison`() {
        val keys = listOf("100", "200").map { it to it.hashCode() }
        val report = app().smali(
            """
            .class public final La/b;
            .super Ljava/lang/Object;
            .method public static g(Ljava/lang/Object;Ljava/lang/Object;)Z
                .registers 3
                if-nez p0, :compare
                if-nez p1, :no
                const/4 v0, 0x1
                return v0
                :no
                const/4 v0, 0x0
                return v0
                :compare
                invoke-virtual {p0, p1}, Ljava/lang/Object;->equals(Ljava/lang/Object;)Z
                move-result v0
                return v0
            .end method
            """,
        ).secretReceiver(
            "Codes",
            """
            invoke-virtual {v0}, Ljava/lang/Object;->hashCode()I
            move-result v1
            sparse-switch v1, :table
            goto :end
            :first
            const-string v2, "${keys[0].first}"
            invoke-static {v0, v2}, La/b;->g(Ljava/lang/Object;Ljava/lang/Object;)Z
            move-result v2
            if-eqz v2, :end
            $open
            goto :end
            :second
            const-string v2, "${keys[1].first}"
            invoke-static {v0, v2}, La/b;->g(Ljava/lang/Object;Ljava/lang/Object;)Z
            move-result v2
            if-eqz v2, :end
            const-string v3, "persist.sys.test"
            invoke-static {v3, v3}, Landroid/os/SystemProperties;->set(Ljava/lang/String;Ljava/lang/String;)V
            goto :end
            :table
            .sparse-switch
                ${keys[0].second} -> :first
                ${keys[1].second} -> :second
            .end sparse-switch
            :end
            """,
        ).analyze()
        assertEquals(setOf("100", "200"), report.codes.map { it.code }.toSet())
        // Действия двух кодов из одного метода не смешиваются.
        assertEquals(mapOf("100" to Risk.VIEW, "200" to Risk.CHANGES_SETTINGS), report.codes.associate { it.code to it.autoRisk })
    }

    @Test
    fun `codes parsed as numbers`() {
        val report = app().secretReceiver(
            "Codes",
            """
            invoke-static {v0}, Ljava/lang/Integer;->parseInt(Ljava/lang/String;)I
            move-result v1
            const/16 v2, 0x4d2
            if-ne v1, v2, :end
            $open
            :end
            """,
        ).analyze()
        assertEquals(mapOf("1234" to CodeState.ACTIVE), report.states())
    }

    @Test
    fun `codes from a map and a resource array`() {
        val report = app().array(0x7f030001, "111", "222").secretReceiver(
            "Codes",
            """
            invoke-virtual {p1}, Landroid/content/Context;->getResources()Landroid/content/res/Resources;
            move-result-object v1
            const v2, 0x7f030001
            invoke-virtual {v1, v2}, Landroid/content/res/Resources;->getStringArray(I)[Ljava/lang/String;
            move-result-object v1
            invoke-static {v1}, Ljava/util/Arrays;->asList([Ljava/lang/Object;)Ljava/util/List;
            move-result-object v1
            invoke-interface {v1, v0}, Ljava/util/List;->contains(Ljava/lang/Object;)Z
            move-result v1
            if-nez v1, :open
            new-instance v1, Ljava/util/HashMap;
            invoke-direct {v1}, Ljava/util/HashMap;-><init>()V
            const-string v2, "333"
            const-class v3, Lcom/example/Info;
            invoke-virtual {v1, v2, v3}, Ljava/util/HashMap;->put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
            invoke-virtual {v1, v0}, Ljava/util/HashMap;->get(Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v1
            if-eqz v1, :end
            :open
            $open
            :end
            """,
        ).analyze()
        assertEquals(setOf("111", "222", "333"), report.codes.map { it.code }.toSet())
        assertTrue(report.codes.all { it.targets.size == 1 })
    }

    @Test
    fun `firmware variants are separated by property`() {
        val app = app().secretReceiver(
            "Codes",
            """
            ${property("ro.vendor.customer", "acme")}
            if-eqz v1, :other
            const-string v1, "1000"
            goto :compare
            :other
            const-string v1, "2000"
            :compare
            invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            $open
            :end
            """,
        )
        val acme = app.analyze(FakeDevice(mapOf("ro.vendor.customer" to "acme")))
        assertEquals(mapOf("1000" to CodeState.ACTIVE, "2000" to CodeState.OTHER_VARIANT), acme.states())
        val plain = app.analyze()
        assertEquals(mapOf("2000" to CodeState.ACTIVE, "1000" to CodeState.OTHER_VARIANT), plain.states())
        val condition = plain.codes.single { it.code == "1000" }.conditions.single()
        assertEquals(DeviceFact.Property("ro.vendor.customer"), condition.fact)
        assertEquals("acme" to null, condition.required to condition.actual)
    }

    @Test
    fun `a property hidden by Android does not decide the variant`() {
        val app = app().secretReceiver(
            "Codes",
            """
            ${property("ro.vendor.customer", "acme")}
            if-eqz v1, :other
            const-string v1, "1000"
            goto :compare
            :other
            const-string v1, "2000"
            :compare
            invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            $open
            :end
            """,
        )
        val hidden = app.analyze(FakeDevice(unreadable = setOf("ro.vendor.customer")))
        assertEquals(mapOf("1000" to CodeState.CONDITION_UNVERIFIED, "2000" to CodeState.CONDITION_UNVERIFIED), hidden.states())
        val condition = hidden.codes.single { it.code == "1000" }.conditions.single()
        assertEquals("acme" to false, condition.required to condition.isReadable)

        val fact = hidden.facts.single { it.fact == DeviceFact.Property("ro.vendor.customer") }
        assertTrue(fact.isSameOn(FakeDevice(unreadable = setOf("ro.vendor.customer"))))
        assertFalse(fact.isSameOn(FakeDevice(mapOf("ro.vendor.customer" to "acme"))), "после чтения через ADB разбор устарел")
        assertFalse(fact.isSameOn(FakeDevice()))
    }

    @Test
    fun `condition that cannot be computed is marked`() {
        val report = app().secretReceiver(
            "Codes",
            """
            invoke-static {}, Lcom/vendor/Hidden;->isLab()Z
            move-result v1
            if-eqz v1, :end
            const-string v1, "777"
            invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            $open
            :end
            """,
        ).analyze()
        assertEquals(mapOf("777" to CodeState.CONDITION_UNVERIFIED), report.states())
    }

    @Test
    fun `missing application makes the target unavailable`() {
        val app = app().secretReceiver(
            "Codes",
            """
            const-string v1, "555"
            invoke-virtual {v0, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            :try_start
            invoke-virtual {p1}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
            move-result-object v1
            const-string v2, "com.vendor.tool"
            const/4 v3, 0x0
            invoke-virtual {v1, v2, v3}, Landroid/content/pm/PackageManager;->getPackageInfo(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;
            :try_end
            .catch Landroid/content/pm/PackageManager${'$'}NameNotFoundException; {:try_start .. :try_end} :end
            $open
            :end
            """,
        )
        val missing = app.analyze()
        assertEquals(mapOf("555" to CodeState.TARGET_UNAVAILABLE), missing.states())
        assertEquals(DeviceFact.Installed("com.vendor.tool"), missing.codes.single().conditions.single().fact)
        assertEquals(mapOf("555" to CodeState.ACTIVE), app.analyze(FakeDevice(installed = setOf("com.vendor.tool"))).states())
    }

    @Test
    fun `handlers listed in assets are created by reflection`() {
        val handler = { code: String, name: String ->
            """
            .method public match(Ljava/lang/String;)Z
                .registers 4
                const-string v0, "$code"
                invoke-virtual {v0, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v0
                return v0
            .end method
            """.trimIndent() + "# $name"
        }
        val report = app()
            .file("assets/handlers", "# список\ncom.example.First\n\ncom.example.Second\ncom.example.Missing\n")
            .type("Base", "Ljava/lang/Object;", ".method public match(Ljava/lang/String;)Z\n.registers 3\nconst/4 v0, 0x0\nreturn v0\n.end method")
            .type("First", "Lcom/example/Base;", handler("901", "First"))
            .type("Second", "Lcom/example/Base;", handler("902", "Second"))
            .secretReceiver(
                "Codes",
                """
                invoke-virtual {p1}, Landroid/content/Context;->getAssets()Landroid/content/res/AssetManager;
                move-result-object v1
                const-string v2, "handlers"
                invoke-virtual {v1, v2}, Landroid/content/res/AssetManager;->open(Ljava/lang/String;)Ljava/io/InputStream;
                move-result-object v1
                new-instance v2, Ljava/io/InputStreamReader;
                invoke-direct {v2, v1}, Ljava/io/InputStreamReader;-><init>(Ljava/io/InputStream;)V
                new-instance v1, Ljava/io/BufferedReader;
                invoke-direct {v1, v2}, Ljava/io/BufferedReader;-><init>(Ljava/io/Reader;)V
                :next
                invoke-virtual {v1}, Ljava/io/BufferedReader;->readLine()Ljava/lang/String;
                move-result-object v2
                if-eqz v2, :end
                :try_start
                invoke-static {v2}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;
                move-result-object v2
                invoke-virtual {v2}, Ljava/lang/Class;->newInstance()Ljava/lang/Object;
                move-result-object v2
                check-cast v2, Lcom/example/Base;
                :try_end
                .catch Ljava/lang/Exception; {:try_start .. :try_end} :next
                invoke-virtual {v2, v0}, Lcom/example/Base;->match(Ljava/lang/String;)Z
                move-result v2
                if-eqz v2, :next
                $open
                :end
                """,
            ).analyze()
        assertEquals(mapOf("901" to CodeState.ACTIVE, "902" to CodeState.ACTIVE), report.states())
    }

    @Test
    fun `code passed to a service is compared there`() {
        val report = app().service("Worker").type(
            "Worker", "Landroid/app/Service;",
            """
            .method public onStartCommand(Landroid/content/Intent;II)I
                .registers 7
                const-string v0, "code"
                invoke-virtual {p1, v0}, Landroid/content/Intent;->getStringExtra(Ljava/lang/String;)Ljava/lang/String;
                move-result-object v0
                const-string v1, "606"
                invoke-static {v0, v1}, Landroid/text/TextUtils;->equals(Ljava/lang/CharSequence;Ljava/lang/CharSequence;)Z
                move-result v0
                if-eqz v0, :end
                const-string v0, "power"
                invoke-virtual {p0, v0}, Landroid/content/Context;->getSystemService(Ljava/lang/String;)Ljava/lang/Object;
                move-result-object v0
                check-cast v0, Landroid/os/PowerManager;
                invoke-virtual {v0, v1}, Landroid/os/PowerManager;->reboot(Ljava/lang/String;)V
                :end
                const/4 v0, 0x1
                return v0
            .end method
            """,
        ).secretReceiver(
            "Codes",
            """
            new-instance v1, Landroid/content/Intent;
            const-class v2, Lcom/example/Worker;
            invoke-direct {v1, p1, v2}, Landroid/content/Intent;-><init>(Landroid/content/Context;Ljava/lang/Class;)V
            const-string v2, "code"
            invoke-virtual {v1, v2, v0}, Landroid/content/Intent;->putExtra(Ljava/lang/String;Ljava/lang/String;)Landroid/content/Intent;
            invoke-virtual {p1, v1}, Landroid/content/Context;->startService(Landroid/content/Intent;)Landroid/content/ComponentName;
            """,
        ).analyze()
        assertEquals("606", report.codes.single().code)
        assertEquals(Risk.CHANGES_SETTINGS, report.codes.single().autoRisk)
    }

    @Test
    fun `when tracing fails the fallback search keeps the code and admits it`() {
        val report = app().secretReceiver(
            "Codes",
            """
            invoke-static {v0}, Lcom/vendor/Crypto;->normalize(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v1
            const-string v2, "31415"
            invoke-virtual {v2, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            $open
            :end
            """,
        ).analyze()
        assertEquals(mapOf("31415" to CodeState.CONDITION_UNVERIFIED), report.states())
        assertEquals(Risk.UNVERIFIED, report.codes.single().autoRisk)
        assertEquals(ProblemKind.INCOMPLETE, report.problem?.kind)
    }

    @Test
    fun `danger two classes away is only a suspicion`() {
        fun chain(steps: Int): Risk {
            val reset = """
                .method public static go()V
                    .registers 1
                    const-string v0, "android.intent.action.FACTORY_RESET"
                    return-void
                .end method
            """.trimIndent()
            val app = TestApp().receiver("Codes").activity("Info")
            fun call(target: String) = """
                .method public onStart()V
                    .registers 1
                    invoke-static {}, Lcom/example/$target;->go()V
                    return-void
                .end method
            """.trimIndent()
            fun forward(target: String) = """
                .method public static go()V
                    .registers 0
                    invoke-static {}, Lcom/example/$target;->go()V
                    return-void
                .end method
            """.trimIndent()
            when (steps) {
                1 -> app.type("Info", "Landroid/app/Activity;", reset)
                2 -> app.type("Info", "Landroid/app/Activity;", call("Second")).type("Second", "Ljava/lang/Object;", reset)
                else -> app.type("Info", "Landroid/app/Activity;", call("Second"))
                    .type("Second", "Ljava/lang/Object;", forward("Third")).type("Third", "Ljava/lang/Object;", reset)
            }
            return app.secretReceiver(
                "Codes",
                """
                const-string v1, "9"
                invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-eqz v1, :end
                $open
                :end
                """,
            ).analyze().codes.single().autoRisk
        }
        assertEquals(listOf(Risk.DANGER, Risk.UNVERIFIED, Risk.VIEW), listOf(chain(1), chain(2), chain(3)))
    }

    @Test
    fun `declared codes and vendor actions`() {
        val report = TestApp()
            .receiver("Declared", hosts = listOf("4636", "225"))
            .receiver("Vendor", action = "com.samsung.android.action.SECRET_CODE", hosts = listOf("0808"))
            .receiver("Other", action = "android.intent.action.VIEW", scheme = "https", hosts = listOf("999"))
            .type("Declared", "Landroid/content/BroadcastReceiver;")
            .analyze()
        assertEquals(setOf("4636", "225", "0808"), report.codes.map { it.code }.toSet())
        assertTrue(report.codes.all { it.source == CodeSource.DECLARED })
        // Приёмник пуст или его класса нет: что он делает, неизвестно.
        assertTrue(report.codes.all { it.autoRisk == Risk.UNVERIFIED })
        assertEquals("com.samsung.android.action.SECRET_CODE", report.codes.single { it.code == "0808" }.action)
    }

    @Test
    fun `application without classes is reported`() {
        val report = TestApp().receiver("Codes").analyze()
        assertEquals(ProblemKind.NO_CODE, report.problem?.kind)
        assertEquals(emptyList(), TestApp().activity("Info").analyze().codes)
    }

    @Test
    fun `application that never had a program is not a problem`() {
        assertEquals(ProblemKind.NO_CODE, TestApp("com.android.phone").analyze(scanLiterals = true).problem?.kind)
        assertNull(TestApp("com.android.phone.overlay").withoutCode().analyze(scanLiterals = true).problem)
        assertNull(TestApp("com.android.phone.overlay").overlay().analyze(scanLiterals = true).problem)
    }

    @Test
    fun `background task without a visible purpose is not promised to be harmless`() {
        val report = app().type("Task", DexClasses.OBJECT).secretReceiver(
            "Codes",
            """
            const-string v1, "729"
            invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v1
            if-eqz v1, :end
            new-instance v1, Lcom/example/Task;
            invoke-direct {v1}, Lcom/example/Task;-><init>()V
            new-instance v2, Landroid/os/Handler;
            invoke-direct {v2}, Landroid/os/Handler;-><init>()V
            invoke-virtual {v2, v1}, Landroid/os/Handler;->post(Ljava/lang/Runnable;)Z
            :end
            """,
        ).analyze()
        assertEquals(Risk.UNVERIFIED, report.codes.single().autoRisk)
    }

    @Test
    fun `source of a code is the class that checks it`() {
        val check = """
            const-string v1, "4242"
            invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
        """
        val direct = app().secretReceiver("Codes", check).analyze().codes.single()
        assertEquals("com.example.Codes", direct.receiver)
        assertEquals("com.example.Codes", direct.handler)

        // Имя `b` дал обфускатор, владельцу оно ничего не скажет: называется тот, кто его вызвал.
        val obfuscated = app().type(
            "b", DexClasses.OBJECT,
            """
            .method public static check(Ljava/lang/String;)V
                .registers 3
                const-string v0, "4242"
                invoke-virtual {v0, p0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                return-void
            .end method
            """,
        ).secretReceiver("Codes", "invoke-static {v0}, Lcom/example/b;->check(Ljava/lang/String;)V").analyze().codes.single()
        assertEquals("4242", obfuscated.code)
        assertEquals("com.example.Codes", obfuscated.handler)
    }

    @Test
    fun `receiver of a Google app hands the code to its real handler`() {
        val report = app().type(
            "Base", "Landroid/content/BroadcastReceiver;",
            """
            .method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V
                .registers 4
                invoke-static {p1, p2}, Lcom/example/Missing;->inject(Ljava/lang/Object;Ljava/lang/Object;)V
                return-void
            .end method
            """,
        ).smali(
            """
            .class public Lcom/example/Codes;
            .super Lcom/example/Base;
            .method public constructor <init>()V
                .registers 1
                invoke-direct {p0}, Lcom/example/Base;-><init>()V
                return-void
            .end method
            .method protected handler(Ljava/lang/Object;)Lcom/example/Handler;
                .registers 3
                check-cast p1, Lcom/example/Entry;
                invoke-interface {p1}, Lcom/example/Entry;->handler()Lcom/example/VoicemailHandler;
                move-result-object v0
                return-object v0
            .end method
            """,
        ).smali(".class public interface abstract Lcom/example/Handler;\n.super Ljava/lang/Object;").type(
            "VoicemailHandler", DexClasses.OBJECT,
            """
            .method public handle(Landroid/content/Intent;I)V
                .registers 8
                iget-object v3, p0, Lcom/example/VoicemailHandler;->context:Landroid/content/Context;
                invoke-virtual {p1}, Landroid/content/Intent;->getData()Landroid/net/Uri;
                move-result-object v0
                invoke-virtual {v0}, Landroid/net/Uri;->getHost()Ljava/lang/String;
                move-result-object v0
                const-string v1, "886266344"
                invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v1
                if-eqz v1, :end
                new-instance v1, Landroid/content/Intent;
                const-class v2, Lcom/example/Info;
                invoke-direct {v1, v3, v2}, Landroid/content/Intent;-><init>(Landroid/content/Context;Ljava/lang/Class;)V
                invoke-virtual {v3, v1}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V
                :end
                return-void
            .end method
            """,
        ).analyze()
        val code = report.codes.single()
        assertEquals("886266344", code.code)
        assertEquals("com.example.VoicemailHandler", code.handler)
        assertEquals("com.example.Info", code.targets.single().className)
        assertNull(report.problem)
    }

    @Test
    fun `declared receiver often opens its screen without checking the code`() {
        val report = TestApp().receiver("Codes", hosts = listOf("4636")).activity("Info").type(info[0], info[1])
            .secretReceiver("Codes", open).analyze()
        assertEquals("com.example.Info", report.codes.single().targets.single().className)
        assertEquals(Risk.VIEW, report.codes.single().autoRisk)
    }

    private fun opener() = TestApp().receiver("Codes", hosts = listOf("4636")).receiver("More").activity("Info").type(info[0], info[1])
        .secretReceiver("Codes", open)
        .secretReceiver("More", open)

    @Test
    fun `when time runs out nothing is promised to be harmless`() {
        val report = opener().analyze(limits = AnalyzerLimits(timeoutMillis = 0))
        assertEquals(ProblemKind.TOO_LARGE, report.problem?.kind)
        assertEquals(listOf("4636"), report.codes.map { it.code })
        assertEquals(Risk.UNVERIFIED, report.codes.single().autoRisk)
    }

    @Test
    fun `cancelling ends the analysis at once`() {
        var checks = 0
        assertFailsWith<CancellationException> { opener().analyze { ++checks > 2 } }
        assertEquals(3, checks)
    }

    private fun dialer() = app().type(
        "Chars", "Ljava/lang/Object;",
        """
        .method public static handle(Landroid/content/Context;Ljava/lang/String;)Z
            .registers 8
            invoke-static {p1}, Landroid/telephony/PhoneNumberUtils;->stripSeparators(Ljava/lang/String;)Ljava/lang/String;
            move-result-object v3
            const-string v0, "*#899#"
            invoke-virtual {v3, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :next
            new-instance v0, Landroid/content/Intent;
            const-class v1, Lcom/example/Info;
            invoke-direct {v0, p0, v1}, Landroid/content/Intent;-><init>(Landroid/content/Context;Ljava/lang/Class;)V
            invoke-virtual {p0, v0}, Landroid/content/Context;->startActivity(Landroid/content/Intent;)V
            const/4 v0, 0x1
            return v0
            :next
            const-string v0, "*#21#"
            invoke-virtual {v3, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            const-string v0, "*#06#"
            invoke-virtual {v3, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
            invoke-static {v3}, Lcom/example/Vendor;->isCode(Ljava/lang/String;)Z
            move-result v0
            return v0
        .end method
        """,
    ).type(
        "Vendor", "Ljava/lang/Object;",
        """
        .method public static isCode(Ljava/lang/String;)Z
            .registers 3
            const-string v0, "acme"
            invoke-static {v0}, Lcom/google/common/collect/ImmutableSet;->of(Ljava/lang/Object;)Lcom/google/common/collect/ImmutableSet;
            move-result-object v0
            sget-object v1, Landroid/os/Build;->MANUFACTURER:Ljava/lang/String;
            invoke-virtual {v0, v1}, Lcom/google/common/collect/ImmutableCollection;->contains(Ljava/lang/Object;)Z
            move-result v0
            if-eqz v0, :no
            const-string v0, "*#87#"
            const-string v1, "*#43#"
            invoke-static {v0, v1}, Lcom/google/common/collect/ImmutableSet;->of(Ljava/lang/Object;Ljava/lang/Object;)Lcom/google/common/collect/ImmutableSet;
            move-result-object v0
            invoke-virtual {v0, p0}, Lcom/google/common/collect/ImmutableCollection;->contains(Ljava/lang/Object;)Z
            move-result v0
            return v0
            :no
            const/4 v0, 0x0
            return v0
        .end method
        """,
    )

    @Test
    fun `dialer literals with their targets`() {
        val app = dialer()
        assertEquals(emptyList(), app.analyze().codes, "без запроса такие коды не ищутся")
        val report = app.analyze(FakeDevice(build = mapOf("MANUFACTURER" to "other")), scanLiterals = true)
        // *#21# и *#43# — запросы к оператору.
        assertEquals(
            mapOf("*#899#" to CodeState.ACTIVE, "*#06#" to CodeState.ACTIVE, "*#87#" to CodeState.OTHER_VARIANT),
            report.states(),
        )
        assertEquals("com.example.Info", report.codes.single { it.code == "*#899#" }.targets.single().className)
        assertEquals("acme", report.codes.single { it.code == "*#87#" }.conditions.single().required)
        assertTrue(report.codes.all { it.source == CodeSource.DIALER })
    }

    @Test
    fun `dialer codes of this manufacturer are active`() {
        val report = dialer().analyze(FakeDevice(build = mapOf("MANUFACTURER" to "acme")), scanLiterals = true)
        assertEquals(CodeState.ACTIVE, report.states()["*#87#"])
    }
}
