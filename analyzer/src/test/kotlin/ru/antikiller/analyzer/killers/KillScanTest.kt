package ru.antikiller.analyzer.killers

import org.junit.Assume.assumeTrue
import org.junit.Test
import ru.antikiller.analyzer.TestApp
import ru.antikiller.analyzer.apk.ApkArchive
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class KillScanTest {
    private val receiver = "Landroid/content/BroadcastReceiver;"

    private fun onReceive(body: String) = """
        .method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V
            .registers 8
            const/4 v0, 0x0
            const-string v1, "com.victim"
            const/4 v2, 0x0
            $body
            return-void
        .end method
    """

    private val stop = "invoke-virtual {v0, v1}, Landroid/app/ActivityManager;->forceStopPackage(Ljava/lang/String;)V"
    private val compareWithScreenOff = """
            const-string v3, "android.intent.action.SCREEN_OFF"
            invoke-virtual {v3, v1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    """

    private fun TestApp.scan() = open { KillScan(it).scan() }

    @Test
    fun `stopping apps when the screen goes off is found`() {
        val code = TestApp().type("Screen", receiver, onReceive("$compareWithScreenOff\n$stop")).scan()
        assertEquals(KillCode(setOf(KillCall.FORCE_STOP), setOf(KillTrigger.SCREEN_OFF), "com.example.Screen"), code)
    }

    @Test
    fun `stopping without a reason is not a killer`() {
        assertNull(TestApp().type("Order", receiver, onReceive(stop)).scan())
    }

    @Test
    fun `screen event without stopping is not a killer`() {
        assertNull(TestApp().type("Screen", receiver, onReceive(compareWithScreenOff)).scan())
    }

    @Test
    fun `a button on a screen is not a killer`() {
        val app = TestApp()
            .type("Main", "Landroid/app/Activity;", ".method public stop()V\n.registers 4\nconst/4 v0, 0x0\nconst/4 v1, 0x0\n$stop\nreturn-void\n.end method")
            .type("Screen", receiver, onReceive("$compareWithScreenOff\ninvoke-virtual {v2}, Lcom/example/Main;->stop()V"))
        assertNull(app.scan())
    }

    @Test
    fun `alarm and a background thread lead to the kill`() {
        val app = TestApp()
            .type(
                "Cleaner", "Landroid/app/Service;",
                """
                .method public onStartCommand(Landroid/content/Intent;II)I
                    .registers 8
                    new-instance v0, Lcom/example/Work;
                    invoke-direct {v0}, Lcom/example/Work;-><init>()V
                    const/4 v0, 0x0
                    return v0
                .end method
                """,
                """
                .method public plan(Landroid/app/AlarmManager;IJLandroid/app/PendingIntent;)V
                    .registers 8
                    invoke-virtual/range {p1 .. p5}, Landroid/app/AlarmManager;->setExact(IJLandroid/app/PendingIntent;)V
                    return-void
                .end method
                """,
            )
            .type(
                "Work", "Ljava/lang/Thread;",
                """
                .method public run()V
                    .registers 4
                    const/4 v0, 0x0
                    const/4 v1, 0x0
                    const/4 v2, 0x0
                    invoke-virtual {v0, v1, v1, v2}, Landroid/app/ActivityManager;->killPids([ILjava/lang/String;Z)Z
                    return-void
                .end method
                """,
            )
        assertEquals(KillCode(setOf(KillCall.KILL_PIDS), setOf(KillTrigger.ALARM), "com.example.Cleaner"), app.scan())
    }

    @Test
    fun `hidden method called by name is found`() {
        val call = """
            $compareWithScreenOff
            const-string v3, "forceStopPackage"
            const/4 v4, 0x0
            const/4 v5, 0x0
            invoke-virtual {v4, v3, v5}, Ljava/lang/Class;->getMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;
        """
        assertEquals(setOf(KillCall.FORCE_STOP), TestApp().type("Screen", receiver, onReceive(call)).scan()?.calls)
    }

    @Test
    fun `own method with the same name is not a system call`() {
        val app = TestApp().type(
            "Screen", receiver,
            onReceive("$compareWithScreenOff\ninvoke-virtual {p0, v1}, Lcom/example/Screen;->removeTask(Ljava/lang/String;)V"),
            ".method public removeTask(Ljava/lang/String;)V\n.registers 2\nreturn-void\n.end method",
        )
        assertNull(app.scan())
    }

    @Test
    fun `cancelled scan stops`() {
        val app = TestApp().type("Screen", receiver, onReceive("$compareWithScreenOff\n$stop"))
        assertFailsWith<CancellationException> { app.open { KillScan(it, isCancelled = { true }).scan() } }
    }

    @Test
    fun `reference apps match the spec`() {
        val killer = reference("com.pri.screenoff.killer")
        assertEquals(setOf(KillCall.FORCE_STOP, KillCall.KILL_PIDS, KillCall.REMOVE_TASK), killer?.calls)
        assertEquals(true, killer?.triggers?.contains(KillTrigger.SCREEN_OFF))
        // Заводской тест тоже вызывает forceStopPackage, но только по команде.
        assertNull(reference("com.pri.factorytest"))
        assertNull(reference("com.pri.pcbafeaturex"))
    }

    private fun reference(packageName: String): KillCode? {
        val file = File(System.getProperty("antikiller.testdata"), "$packageName.apk")
        if (!file.exists()) println("ПРОПУЩЕНО: нет ${file.path}. Файл с телефона передаёт владелец, см. docs/testing.md")
        assumeTrue("нет testdata/${file.name}", file.exists())
        return ApkArchive(file).use { KillScan(it).scan() }
    }
}
