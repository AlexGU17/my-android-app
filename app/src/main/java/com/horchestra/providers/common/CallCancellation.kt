package com.horchestra.providers.common

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.io.IOException

/**
 * Runs a blocking OkHttp call with structured coroutine cancellation.
 *
 * OkHttp's execute() is blocking. Cancelling a coroutine or expiring withTimeout
 * does not by itself guarantee that the socket read is interrupted. The watcher
 * is started undispatched before execute() and cancels the Call when its scope
 * completes, including timeout and caller cancellation.
 */
internal suspend fun <T> Call.runCancellable(block: suspend (Call) -> T): T {
    val call = this
    return try {
        coroutineScope {
            val cancellationWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                withContext(Dispatchers.IO) { block(call) }
            } finally {
                cancellationWatcher.cancel()
            }
        }
    } catch (error: IOException) {
        // OkHttp reports Call.cancel() as IOException. Preserve the coroutine's
        // cancellation/timeout cause rather than misclassifying it as a network error.
        currentCoroutineContext().ensureActive()
        throw error
    }
}
