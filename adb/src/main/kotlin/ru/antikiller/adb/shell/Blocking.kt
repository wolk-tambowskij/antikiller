package ru.antikiller.adb.shell

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Блокирующий ввод-вывод с настоящим тайм-аутом. Отмена вызывает [onCancel] (закрыть сокет, убить
 * процесс) и сразу возвращает управление, не дожидаясь, пока зависшее чтение заметит закрытие.
 */
internal suspend fun <T> cancellableBlocking(
    dispatcher: CoroutineDispatcher,
    onCancel: () -> Unit,
    block: () -> T,
): T {
    val result = CompletableDeferred<T>()
    val scope = CoroutineScope(dispatcher)
    scope.launch { result.completeWith(runCatching(block)) }
    try {
        return result.await()
    } catch (e: CancellationException) {
        scope.launch { runCatching(onCancel) }
        throw e
    }
}

private fun <T> CompletableDeferred<T>.completeWith(result: Result<T>) {
    result.fold(onSuccess = { complete(it) }, onFailure = { completeExceptionally(it) })
}
