@file:Suppress("BlockingMethodInNonBlockingContext", "DEPRECATION")

package fluxo.io.rad

import androidx.annotation.RequiresApi
import fluxo.io.internal.AccessorAwareRad
import fluxo.io.internal.RadHandle
import fluxo.io.internal.SharedDataAccessor
import fluxo.io.nio.aRead
import fluxo.io.nio.positionCompat
import fluxo.io.nio.readAtMost
import fluxo.io.rad.AsyncFileChannelRad.AsyncFileChannelAccess
import fluxo.io.util.checkPosOffsetAndMaxLength
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousFileChannel
import java.util.concurrent.ExecutionException
import javax.annotation.concurrent.ThreadSafe
import kotlin.math.min

/**
 * [RandomAccessData] implementation backed by a [AsynchronousFileChannel].
 *
 * WARNING: [AsynchronousFileChannel] is super slow for all platforms.
 * Seems to be the slowest possible IO API for JVM/Android.
 * Also, it often has [OutOfMemoryError] (Direct buffer memory) problems.
 *
 * @param access provides access to the underlying channel
 * @param offset the offset of the section
 * @param size the length of the section
 */
@ThreadSafe
@RequiresApi(26)
@Deprecated("Not recommended for usage, it's super slow and often has OOM problems.")
internal class AsyncFileChannelRad
private constructor(
    access: AsyncFileChannelAccess,
    offset: Long,
    size: Long,
    owner: RadHandle? = null,
) :
    AccessorAwareRad<AsyncFileChannelAccess>(access, offset, size, owner) {

    /**
     * Create a new [AsyncFileChannelRad] backed by the specified [channel].
     * @param channel the underlying channel
     */
    constructor(
        channel: AsynchronousFileChannel,
        offset: Long,
        size: Long,
    ) : this(AsyncFileChannelAccess(channel), offset, size)


    override val hasNativeBufferRead: Boolean get() = true

    override fun view0(
        access: AsyncFileChannelAccess, globalPosition: Long, length: Long, owner: RadHandle?,
    ) = AsyncFileChannelRad(access, globalPosition, length, owner)

    override suspend fun readAsync0(
        buffer: ByteArray, position: Long, offset: Int, maxLength: Int,
    ): Int {
        checkPosOffsetAndMaxLength(size, buffer, position, offset, maxLength)
        val buf = ByteBuffer.wrap(buffer, offset, min(maxLength, buffer.size - offset))
        return readAsync0(buf, position)
    }


    override fun read0(buffer: ByteBuffer, position: Long): Int =
        readInRange(buffer, position) { access.read(it, offset + position) }

    override suspend fun readAsync0(buffer: ByteBuffer, position: Long): Int =
        readInRange(buffer, position) { access.readSuspending(it, offset + position) }

    private inline fun readInRange(
        buffer: ByteBuffer, position: Long, read: (ByteBuffer) -> Int,
    ): Int {
        val srcLen = size
        if (position < 0L) {
            throw IndexOutOfBoundsException("srcPos=$position, srcLen=$srcLen")
        }
        if (position >= srcLen) {
            return -1
        }
        return buffer.readAtMost(srcLen - position, read)
    }


    internal class AsyncFileChannelAccess(
        private val api: AsynchronousFileChannel,
    ) : SharedDataAccessor(resources = arrayOf(api)) {

        override val size: Long = api.size()

        @Throws(IOException::class)
        override fun read(bytes: ByteArray, position: Long, offset: Int, length: Int): Int =
            read(ByteBuffer.wrap(bytes, offset, length), position)

        @Throws(IOException::class)
        fun read(buffer: ByteBuffer, position: Long): Int =
            withLease { readBlocking(buffer, position) }

        // The lease spans the suspension, so the channel cannot be closed under a pending read.
        @Throws(IOException::class)
        suspend fun readSuspending(buffer: ByteBuffer, position: Long): Int =
            withLease { api.aRead(buffer, position) }

        /**
         * Waits on the channel's own future, not `runBlocking`: coroutines are an optional
         * dependency, and cancelling [aRead] on an interrupt would close the channel for every
         * handle. Call it inside the lease.
         *
         * An interrupt fails the read only after the system has finished it. Returning earlier
         * would let the system write into [buffer] after the caller has reused it, and end the
         * lease too soon.
         */
        @Throws(IOException::class)
        private fun readBlocking(buffer: ByteBuffer, position: Long): Int {
            val start = buffer.position()
            var interrupted = Thread.interrupted() // Cleared for the wait, set again at the end.
            try {
                var pending = if (interrupted) null else api.read(buffer, position)
                while (pending != null) {
                    try {
                        val count = pending.get()
                        if (!interrupted) return count
                        buffer.positionCompat(start)
                        pending = null
                    } catch (_: InterruptedException) {
                        interrupted = true
                    }
                }
                throw InterruptedIOException("Thread interrupted")
            } catch (e: ExecutionException) {
                throw when (val cause = e.cause ?: e) {
                    is IOException, is RuntimeException, is Error -> cause
                    else -> IOException("Asynchronous read failed", cause)
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }
}
