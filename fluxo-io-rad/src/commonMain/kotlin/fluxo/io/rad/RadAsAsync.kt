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
 * still queued when the caller is cancelled, use the overload that takes a function:
 * `rad.asAsync { read -> withContext(Dispatchers.IO) { read() } }`.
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
    return BlockingAsAsync(this) { read ->
        // The blocking call may still write to the destination after cancellation is requested,
        // so nothing here resumes the caller before it ends.
        suspendCoroutine { caller ->
            suspend { read() }.startCoroutine(Continuation(blockingContext, caller::resumeWith))
        }
    }
}

/**
 * Runs each blocking read through [offload], which decides where it runs and what cancellation
 * does. With `kotlinx-coroutines`, a cancelled caller's queued read never starts:
 * ```
 * rad.asAsync { read -> withContext(Dispatchers.IO) { read() } }
 * ```
 *
 * [offload] must call `read` once at most, on a thread that may block, and return its result.
 * It must not return or throw while `read` still runs, since the caller then reuses the
 * destination: `withContext` waits for it, a hand-written continuation has to.
 *
 * The result takes over this handle, as with the other overload.
 */
public fun RandomAccessData.asAsync(
    offload: suspend (read: () -> Int) -> Int,
): AsyncRandomAccessData = BlockingAsAsync(this, offload)

/**
 * Each call is ONE [offload]: the whole blocking call (a `readFully` loop included) runs in it,
 * then the caller resumes on its own dispatcher. Lifetime is entirely the wrapped
 * [rad]'s: slices wrap its slices and closing closes it, so no state of its own exists here.
 *
 * Both overloads use only the standard library (`startCoroutine` dispatches through the context's
 * interceptor), so kotlinx-coroutines stays an optional dependency of this library.
 */
@ThreadSafe
private class BlockingAsAsync(
    private val rad: RandomAccessData,
    private val offload: suspend (read: () -> Int) -> Int,
) : AsyncRandomAccessData {

    override val size: Long get() = rad.size

    override fun slice(position: Long, length: Long): AsyncRandomAccessData =
        BlockingAsAsync(rad.slice(position, length), offload)

    override fun share(): AsyncRandomAccessData = BlockingAsAsync(rad.share(), offload)

    override suspend fun read(buffer: ByteArray, position: Long, offset: Int, maxLength: Int) =
        offload { rad.read(buffer, position, offset, maxLength) }

    override suspend fun readFully(
        buffer: ByteArray, position: Long, offset: Int, maxLength: Int,
    ) = offload { rad.readFully(buffer, position, offset, maxLength) }

    override fun close() = rad.close()
}
