package ru.antikiller.app.codes

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.antikiller.analyzer.Condition
import ru.antikiller.analyzer.DeviceFact
import ru.antikiller.analyzer.KnownFact
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.Signal
import ru.antikiller.analyzer.SignalKind
import ru.antikiller.analyzer.apk.ComponentKind
import ru.antikiller.analyzer.codes.CodeExtra
import ru.antikiller.analyzer.codes.CodeIntent
import ru.antikiller.analyzer.codes.CodeSource
import ru.antikiller.analyzer.codes.CodeState
import ru.antikiller.analyzer.codes.CodeTarget
import ru.antikiller.analyzer.codes.ExtraKind
import ru.antikiller.analyzer.codes.FoundCode
import ru.antikiller.analyzer.codes.PackageProblem
import ru.antikiller.analyzer.codes.PackageReport
import ru.antikiller.analyzer.codes.ProblemKind
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScanCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val report = PackageReport(
        "com.example", 5_000_000_000,
        listOf(
            FoundCode(
                "com.example", 5_000_000_000, "0000", CodeSource.HIDDEN, CodeState.OTHER_VARIANT, "action", "Receiver", "com.example.Handler",
                listOf(Condition(DeviceFact.Property("ro.a"), "x", null, isReadable = false)),
                listOf(CodeTarget(ComponentKind.ACTIVITY, "com.example", "Info", null, Localized("Сведения", "Info"), true)),
                listOf(Localized("Готово", "Done")),
                listOf(Signal(SignalKind.FACTORY_RESET, "Info", "wipe", 1)),
                CodeIntent("com.example", "Info", extras = listOf(CodeExtra("a", ExtraKind.TEXT, null), CodeExtra("b", ExtraKind.LONG, "7"))),
                Risk.DANGER,
            ),
        ),
        PackageProblem(ProblemKind.INCOMPLETE, "Receiver"),
        listOf(KnownFact(DeviceFact.Installed("a.b"), "true"), KnownFact(DeviceFact.Build("BRAND"), "RugOne")),
    )

    @Test
    fun `result survives a restart`() {
        val file = File(folder.root, "codes.json")
        val saved = ScanCache(file, "firmware 1").save(listOf(report), isComplete = true, hadShell = false)
        assertEquals(saved, ScanCache(file, "firmware 1").load())
        assertEquals(listOf(report), saved.reports)
        assertNull(ScanCache(file, "firmware 2").load(), "после обновления прошивки всё разбирается заново")
    }

    @Test
    fun `missing and damaged files are ignored`() {
        val file = File(folder.root, "codes.json")
        assertNull(ScanCache(file, "k").load())
        file.writeText("{\"key\":\"k\"")
        assertNull(ScanCache(file, "k").load())
    }
}
