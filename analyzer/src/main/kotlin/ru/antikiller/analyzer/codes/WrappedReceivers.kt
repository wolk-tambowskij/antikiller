package ru.antikiller.analyzer.codes

import ru.antikiller.analyzer.apk.DexClasses
import ru.antikiller.analyzer.apk.DexMethod
import ru.antikiller.analyzer.vm.Machine

/**
 * Приёмники-обёртки. Так устроены приложения Google: в самом приёмнике нет ничего, кроме метода,
 * который возвращает настоящий обработчик, а `onReceive` общий для всех и состоит из внедрения
 * зависимостей и трассировки. Прогонять эту обвязку долго и бесполезно, поэтому обработчик
 * вызывается сразу.
 */
internal class WrappedReceivers(private val dex: DexClasses) {

    /** Методы настоящих обработчиков, получающие намерение. Пусто, если приёмник обычный. */
    fun handlers(receiver: String): List<DexMethod> {
        val own = dex.find(receiver)?.methods?.values.orEmpty().filter { it.hasCode }
        if (own.isEmpty() || own.any { it.name == "onReceive" }) return emptyList()
        return own.filter { it.name != "<init>" && it.name != "<clinit>" }
            .flatMap { method -> method.body?.let { body -> body.instructions.indices.mapNotNull { body.call(it)?.returnType } }.orEmpty() }
            .distinct()
            .mapNotNull(dex::find)
            .flatMap { it.methods.values }
            .filter { it.hasCode && Machine.INTENT in it.parameterTypes }
    }
}
