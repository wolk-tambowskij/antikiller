package ru.antikiller.analyzer.killers

import org.junit.Test
import ru.antikiller.analyzer.TestApp
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServiceOutlineTest {
    private val service = """
        .field public static final TRANSACTION_setAppWhitelist:I = 0x5
        .field private static final FILE:Ljava/lang/String; = "/data/system/list.xml"
        .field private mList:Ljava/util/List;
        .method public setAppWhitelist(Ljava/util/List;[I)V
            .registers 5
            const-string v0, "android.permission.SECRET"
            invoke-virtual {p0, v0}, Lcom/example/SpeedService;->enforce(Ljava/lang/String;)V
            invoke-static {v0, v0}, Landroid/util/Slog;->d(Ljava/lang/String;Ljava/lang/String;)I
            iput-object p1, p0, Lcom/example/SpeedService;->mList:Ljava/util/List;
            sput-object p1, Lcom/example/utils/a;->n:Ljava/util/List;
            sget v0, Lcom/example/R${"$"}string;->name:I
            return-void
        .end method
    """

    @Test
    fun `methods, their texts, calls and constants are listed`() {
        val lines = TestApp().type("SpeedService", "Landroid/os/Binder;", service).type("Other", "Ljava/lang/Object;", "").open { ServiceOutline(it).read("SPEED") }
        assertEquals("com.example.SpeedService : Binder", lines.first())
        assertTrue("  TRANSACTION_setAppWhitelist = 5" in lines)
        assertTrue("  FILE = \"/data/system/list.xml\"" in lines)
        val at = lines.indexOf("  setAppWhitelist(List, int[]): void")
        assertEquals(listOf("    \"android.permission.SECRET\"", "    -> mList, utils.a.n, SpeedService.enforce"), lines.subList(at + 1, at + 3))
        assertTrue(lines.none { "Other" in it || "Slog" in it })
    }
}
