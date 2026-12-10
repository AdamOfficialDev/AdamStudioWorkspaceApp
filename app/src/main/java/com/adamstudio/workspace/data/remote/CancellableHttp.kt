package com.adamstudio.workspace.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.coroutineContext

internal inline fun <T> suspendRunCatching(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
}

internal suspend fun <T> Call.executeCancellable(
    activeCalls: MutableSet<Call>? = null,
    block: suspend (Response) -> T,
): T {
    coroutineContext.ensureActive()
    activeCalls?.add(this)
    return try {
        coroutineScope {
            var completedNormally = false
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!completedNormally) {
                        cancel()
                    }
                }
            }
            try {
                execute().use { resp ->
                    coroutineContext.ensureActive()
                    val result = block(resp)
                    completedNormally = true
                    result
                }
            } catch (e: IOException) {
                if (!coroutineContext.isActive || isCanceled()) {
                    throw CancellationException("HTTP request cancelled", e)
                }
                throw e
            } finally {
                completedNormally = true
                watcher.cancel()
            }
        }
    } finally {
        activeCalls?.remove(this)
    }
}
