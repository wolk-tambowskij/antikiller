package ru.antikiller.analyzer.apk

import org.junit.Test
import ru.antikiller.analyzer.TestApp
import java.lang.ref.WeakReference
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/** У сервисов Google больше десятка dex по 9 МБ: в память телефона они помещаются только по частям. */
class DexClassesTest {
    private val base = "Ljava/lang/Object;"
    private val app = TestApp().type("First", base).code(TestApp().type("Second", base)).code(TestApp().type("Third", base))

    /** Места хватает только на один dex. */
    private fun <T> withTightMemory(action: (DexClasses) -> T): T = app.open { action(DexClasses(it, maxLoadedBytes = 1)) }

    private fun DexClasses.file(name: String) = assertNotNull(find("Lcom/example/$name;")).definition.dexFile

    @Test
    fun `unloaded dex does not stay in memory`() = withTightMemory { dex ->
        val first = WeakReference(dex.file("First"))
        dex.file("Second")
        repeat(50) {
            if (first.get() != null) {
                System.gc()
                Thread.sleep(20)
            }
        }
        assertNull(first.get())
        assertEquals("Lcom/example/First;", dex.find("Lcom/example/First;")?.type)
    }

    @Test
    fun `dex still in use is not read twice`() = withTightMemory { dex ->
        val first = dex.file("First")
        dex.file("Second")
        dex.file("Third")
        assertSame(first, dex.file("First"))
    }
}
