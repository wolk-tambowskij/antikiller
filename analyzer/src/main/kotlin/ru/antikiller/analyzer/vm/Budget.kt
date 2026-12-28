package ru.antikiller.analyzer.vm

import java.util.concurrent.CancellationException

/** Сколько ещё можно разбирать приложение. */
internal class Budget(private val deadlineNanos: Long, private val isCancelled: () -> Boolean) {

    /**
     * Истекло ли время: тогда разбор заканчивается с тем, что успел узнать.
     * @throws CancellationException если владелец нажал «Отмена»: неполный результат уже никому не нужен
     */
    val isOver: Boolean
        get() {
            checkCancelled()
            return System.nanoTime() - deadlineNanos > 0
        }

    fun checkCancelled() {
        if (isCancelled()) throw CancellationException("cancelled by the owner")
    }
}
