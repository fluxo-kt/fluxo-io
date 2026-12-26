@file:JvmName("RadCoroutines")

package fluxo.io.rad.coroutines

import fluxo.io.IOException
import fluxo.io.rad.AsyncRandomAccessData
import fluxo.io.rad.RandomAccessData
import kotlin.coroutines.cancellation.CancellationException
import kotlin.jvm.JvmName
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Opens the file at [path] for suspending reads. Neither opening nor reading blocks the caller,
 * so it is safe on a UI thread:
 * ```
 * AsyncRandomAccessData.open(path).use { data ->
 *     val count = data.read(buffer, position)
 * }
 * ```
 * Cancelling a read frees the caller as soon as [read][AsyncRandomAccessData.read] no longer
 * uses the buffer: at once if it has not started, else when it ends. The file stays open for
 * its other readers. Close the returned handle once.
 *
 * @throws IOException if the file cannot be opened
 */
@Throws(IOException::class, CancellationException::class)
public suspend fun AsyncRandomAccessData.Companion.open(path: String): AsyncRandomAccessData =
    openFile(path)

/**
 * This data with suspending reads, for a source that has no suspending way to open it (Android
 * descriptors, streams, memory). Cancellation works as for [open].
 *
 * Takes over this handle: closing the result closes this data. To keep using this one as well,
 * adapt another handle: `rad.share().asAsync()`.
 *
 * @param dispatcher runs the blocking reads. The default suits files; pass your own only to
 *  limit parallel reads or to control them in a test. JS and Wasm have one thread, so there a
 *  read blocks it on any dispatcher.
 */
public fun RandomAccessData.asAsync(
    dispatcher: CoroutineDispatcher = blockingReads,
): AsyncRandomAccessData = DispatchedReads(this, dispatcher)

/** Where blocking reads go unless the caller says otherwise. */
internal expect val blockingReads: CoroutineDispatcher

/** The platform's own asynchronous reads if it has them, else blocking ones on [blockingReads]. */
internal expect suspend fun openFile(path: String): AsyncRandomAccessData

/** Runs the blocking [open] on [dispatcher], and never leaks what it opened. */
internal suspend fun openOn(
    dispatcher: CoroutineDispatcher, open: () -> RandomAccessData,
): AsyncRandomAccessData {
    var unclaimed: RandomAccessData? = null
    try {
        withContext(dispatcher) { unclaimed = open() }
        return checkNotNull(unclaimed).asAsync(dispatcher).also { unclaimed = null }
    } finally {
        // A caller cancelled during the open gets an exception instead of the handle to close.
        unclaimed?.close()
    }
}

/**
 * `withContext` holds the two promises callers rely on: a cancelled read that is still queued
 * never starts, and one that runs is waited for, so the buffer is never written to after the
 * call ends. Lifetime is entirely the wrapped [rad]'s, so no state of its own exists here.
 */
private class DispatchedReads(
    private val rad: RandomAccessData,
    private val dispatcher: CoroutineDispatcher,
) : AsyncRandomAccessData {

    override val size: Long get() = rad.size

    override fun slice(position: Long, length: Long): AsyncRandomAccessData =
        DispatchedReads(rad.slice(position, length), dispatcher)

    override fun share(): AsyncRandomAccessData = DispatchedReads(rad.share(), dispatcher)

    override suspend fun read(buffer: ByteArray, position: Long, offset: Int, maxLength: Int) =
        withContext(dispatcher) { rad.read(buffer, position, offset, maxLength) }

    // One dispatch for the whole loop, not one per partial read.
    override suspend fun readFully(
        buffer: ByteArray, position: Long, offset: Int, maxLength: Int,
    ) = withContext(dispatcher) { rad.readFully(buffer, position, offset, maxLength) }

    override fun close() = rad.close()
}
