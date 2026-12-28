package ru.antikiller.analyzer.codes

import kotlinx.serialization.Serializable
import ru.antikiller.analyzer.Condition
import ru.antikiller.analyzer.KnownFact
import ru.antikiller.analyzer.Localized
import ru.antikiller.analyzer.Risk
import ru.antikiller.analyzer.Signal
import ru.antikiller.analyzer.apk.ComponentKind

enum class CodeSource {
    /** Код записан в манифесте. */
    DECLARED,

    /** Приёмник получает все коды и сравнивает их сам. */
    HIDDEN,

    /** Код обрабатывает само приложение «Телефон» или инженерное меню. */
    DIALER,

    /** `*#06#` и `*#07#`: есть на любом телефоне. */
    STANDARD,
}

enum class CodeState {
    ACTIVE,

    /** Код есть, но условие, при котором он работает, вычислить не удалось. */
    CONDITION_UNVERIFIED,

    /** Код срабатывает, но открыть ему нечего: нет приложения или не задано свойство. */
    TARGET_UNAVAILABLE,

    /** Работает только в прошивке для другого заказчика. */
    OTHER_VARIANT,
}

/** Что откроется после набора кода. */
@Serializable
data class CodeTarget(
    val kind: ComponentKind,
    /** Пакет или null, если намерение без адресата. */
    val packageName: String?,
    val className: String?,
    val action: String?,
    /** Название экрана на языках приложения. */
    val title: Localized? = null,
    /** Компонент этого же приложения. */
    val isOwn: Boolean = false,
)

enum class ExtraKind { TEXT, INT, LONG, BOOLEAN }

@Serializable
data class CodeExtra(val name: String, val kind: ExtraKind, val value: String?)

/** Намерение, которым программа открывает экран: со всем содержимым, чтобы его можно было повторить. */
@Serializable
data class CodeIntent(
    val packageName: String? = null,
    val className: String? = null,
    val action: String? = null,
    val data: String? = null,
    val categories: List<String> = emptyList(),
    val flags: Int = 0,
    val extras: List<CodeExtra> = emptyList(),
)

@Serializable
data class FoundCode(
    val packageName: String,
    val versionCode: Long,
    /** Сам код без обвязки: `8802`; для [CodeSource.DIALER] и [CodeSource.STANDARD] целиком: `*#899#`. */
    val code: String,
    val source: CodeSource,
    val state: CodeState = CodeState.ACTIVE,
    /** Action приёмника: по нему определяется, как набирать код. */
    val action: String? = null,
    val receiver: String? = null,
    /** Класс, который сравнивает набранный код с этим. null: не установлен. */
    val handler: String? = null,
    /** Чего не хватает: для [CodeState.TARGET_UNAVAILABLE] и [CodeState.OTHER_VARIANT]. */
    val conditions: List<Condition> = emptyList(),
    val targets: List<CodeTarget> = emptyList(),
    /** Надписи, которые код показывает поверх экрана. */
    val messages: List<Localized> = emptyList(),
    val signals: List<Signal> = emptyList(),
    /** Код только открывает этот экран. null: делает что-то ещё, или проследить удалось не всё. */
    val opens: CodeIntent? = null,
    /** Оценка по коду программы, без словаря. */
    val autoRisk: Risk = Risk.UNVERIFIED,
)

enum class ProblemKind {
    /** Файл не читается или повреждён. */
    UNREADABLE,

    /** Код программы в APK заявлен, но его там нет: прошивка вынесла его в служебный каталог. */
    NO_CODE,

    /** Приёмник получает все коды, но сравнение найти не удалось или найдено не всё. */
    INCOMPLETE,

    /** Не хватило времени или памяти. */
    TOO_LARGE,
}

@Serializable
data class PackageProblem(val kind: ProblemKind, val detail: String = "")

/** Результат разбора одного приложения. */
@Serializable
data class PackageReport(
    val packageName: String,
    val versionCode: Long,
    val codes: List<FoundCode>,
    val problem: PackageProblem? = null,
    /** Свойства телефона, от которых зависел результат. */
    val facts: List<KnownFact> = emptyList(),
)
