@file:JvmMultifileClass
@file:JvmName("Rad")

package fluxo.io.rad

import fluxo.io.internal.ThreadSafe
import kotlin.coroutines.Continuation
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.jvm.JvmMultifileClass
import kotlin.jvm.JvmName

/**
 * Runs each blocking read through [blockingContext], e.g. `rad.asAsync(Dispatchers.IO)`.
 * Choose a dispatcher that moves blocking work off the caller's thread. The adapter checks
 * for an interceptor, so an inline dispatcher can still block the caller.
 *
 * Queued and in-flight reads can run to completion after caller cancellation. The call stays
 * suspended until it can safely give the destination back to the caller. To skip a read that is
 * still queued when the caller is cancelled, call the blocking read directly instead:
 * `withContext(Dispatchers.IO) { rad.readFully(buffer) }`.
 *
 * The result takes over this handle: closing it closes this data. To keep using this one
 * as well, adapt a separate handle: `rad.share().asAsync(Dispatchers.IO)`.
 *
 * @param blockingContext where blocking reads run; must contain a dispatcher
 * @throws IllegalArgumentException if [blockingContext] has no dispatcher, since reads would
 *  then block whichever thread resumes the caller
 */
public fun RandomAccessData.asAsync(blockingContext: CoroutineContext): AsyncRandomAccessData {
    requireNotNull(blockingContext[ContinuationInterceptor]) {
        "asAsync needs a dispatcher to run blocking reads on, e.g. asAsync(Dispatchers.IO); " +
            "got $blockingContext"
    }
    return BlockingAsAsync(this, blockingContext)
}

/**
 * Each call is ONE dispatch: the whole blocking call (a `readFully` loop included) runs on
 * [context], then the caller resumes on its own dispatcher. Lifetime is entirely the wrapped
 * [rad]'s: slices wrap its slices and closing closes it, so no state of its own exists here.
 *
 * Uses only stdlib coroutine intrinsics: `startCoroutine` dispatches through the context's
 * interceptor, so kotlinx-coroutines stays an optional dependency of this library.
 */
@ThreadSafe
private class BlockingAsAsync(
    private val rad: RandomAccessData,
    private val context: CoroutineContext,
) : AsyncRandomAccessData {

    override val size: Long get() = rad.size

    override fun slice(position: Long, length: Long): AsyncRandomAccessData =
        BlockingAsAsync(rad.slice(position, length), context)

    override fun share(): AsyncRandomAccessData = BlockingAsAsync(rad.share(), context)

    override suspend fun read(buffer: ByteArray, position: Long, offset: Int, maxLength: Int) =
        runBlockingCall { rad.read(buffer, position, offset, maxLength) }

    override suspend fun readFully(
        buffer: ByteArray, position: Long, offset: Int, maxLength: Int,
    ) = runBlockingCall { rad.readFully(buffer, position, offset, maxLength) }

    override fun close() = rad.close()

    // The blocking call may still write to the destination after cancellation is requested.
    private suspend inline fun <T> runBlockingCall(crossinline call: () -> T): T =
        suspendCoroutine { caller ->
            suspend { call() }.startCoroutine(Continuation(context, caller::resumeWith))
        }
}
