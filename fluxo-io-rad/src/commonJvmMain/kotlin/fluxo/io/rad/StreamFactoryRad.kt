// Contains code adapted from Apache-2.0 projects: see NOTICE.

package fluxo.io.rad

import fluxo.io.Closeable
import fluxo.io.EOFException
import fluxo.io.IOException
import fluxo.io.LOGGER
import fluxo.io.internal.AccessorAwareRad
import fluxo.io.internal.RadHandle
import fluxo.io.internal.SharedDataAccessor
import fluxo.io.nio.clearCompat
import fluxo.io.nio.limitCompat
import fluxo.io.nio.readAtMost
import fluxo.io.nio.readViaArray
import fluxo.io.rad.StreamFactoryRad.StreamFactory
import fluxo.io.rad.StreamFactoryRad.StreamFactoryAccess
import fluxo.io.util.EMPTY_AUTO_CLOSEABLE_ARRAY
import fluxo.io.util.closeOnFailure
import java.io.DataInput
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ReadOnlyBufferException
import java.nio.channels.FileChannel
import java.nio.channels.ReadableByteChannel
import java.util.TreeMap
import kotlin.math.min
import javax.annotation.concurrent.ThreadSafe

/**
 * [RandomAccessData] implementation backed by a [StreamFactory] ([InputStream], [DataInput], etc.).
 * It provides random data access by creating a dynamic pool of data streams.
 *
 * @param access provides access to the underlying data
 * @param offset the offset of the section
 * @param size the length of the section
 *
 * @see org.springframework.boot.loader.data.RandomAccessDataFile
 */
@ThreadSafe
@Suppress("KDocUnresolvedReference")
internal class StreamFactoryRad
private constructor(
    access: StreamFactoryAccess,
    offset: Long,
    size: Long,
    owner: RadHandle? = null,
) :
    AccessorAwareRad<StreamFactoryAccess>(access, offset, size, owner) {

    constructor(
        factory: StreamFactory<*>,
        offset: Long,
        size: Long,
        maxPoolSize: Int,
    ) : this(StreamFactoryAccess(factory, maxPoolSize), offset, size)


    override fun view0(
        access: StreamFactoryAccess, globalPosition: Long, length: Long, owner: RadHandle?,
    ) = StreamFactoryRad(access, globalPosition, length, owner)

    override fun read0(buffer: ByteBuffer, position: Long): Int {
        val sourceSize = size
        if (position < 0L) {
            throw IndexOutOfBoundsException("srcPos=$position, srcLen=$sourceSize")
        }
        if (position >= sourceSize) return -1
        return buffer.readAtMost(sourceSize - position) {
            // Seeking a pooled stream can itself consume input, so validate before borrowing it.
            if (it.isReadOnly) throw ReadOnlyBufferException()
            access.read(it, offset + position)
        }
    }

    internal class StreamFactoryAccess(
        private val factory: StreamFactory<*>,
        private val maxPoolSize: Int,
    ) : SharedDataAccessor(resources = EMPTY_AUTO_CLOSEABLE_ARRAY) {

        init {
            require(maxPoolSize >= 0) { "maxPoolSize must be nonnegative: $maxPoolSize" }
        }

        /**
         * Pool of opened streams.
         * Also, used as a lock for synchronization.
         *
         * Key: the current position of the stream in the source data.
         */
        private val pool = if (maxPoolSize == 0) null else TreeMap<Long, PooledStream<*>>()

        override val size: Long get() = factory.size

        // The lease keeps the pool from being drained while this read runs, so a stream taken
        // or re-pooled here can never leak past the drain, and a slow user `factory()` never
        // blocks `close` (the drain just runs when the last read ends). The monitor only
        // guards the TreeMap.
        override fun read(bytes: ByteArray, position: Long, offset: Int, length: Int): Int =
            withLease { readLeased(position) { it.read(bytes, offset, length) } }

        internal fun read(buffer: ByteBuffer, position: Long): Int =
            withLease { readLeased(position) { it.read(buffer) } }

        private inline fun readLeased(position: Long, readInto: (PooledStream<*>) -> Int): Int {
            val pool = pool
            var streamOffset = 0L
            val stream = pool?.let {
                synchronized(it) {
                    val entry = it.floorEntry(position) ?: return@synchronized null
                    streamOffset = entry.key
                    it.remove(entry.key)
                }
            } ?: factory()

            val read = stream.closeOnFailure {
                stream.skipFully(position - streamOffset)
                val count = readInto(stream)
                if (count == 0) throw IOException("Blocking stream made no progress")
                count
            }
            val newPosition = position + read
            if (pool == null || read < 0 || newPosition >= size) {
                stream.closeAfterRead()
                return read
            }

            // A bounded insertion displaces at most one stream. Finish updating the map
            // before closing it: provider close can block, reenter the pool or fail.
            val victim = synchronized(pool) {
                pool.put(newPosition, stream)
                    ?: if (pool.size > maxPoolSize) pool.pollLastEntry()?.value else null
            }
            victim?.closeAfterRead()
            return read
        }

        override fun releaseApi() {
            // Release starts only after the last read lease ends, so nobody can use the map.
            val pool = pool ?: return
            var failure: Throwable? = null
            while (true) {
                val stream = pool.pollFirstEntry()?.value ?: break
                try {
                    stream.close()
                } catch (e: Throwable) {
                    val first = failure
                    if (first == null) failure = e else if (first !== e) first.addSuppressed(e)
                }
            }
            failure?.let { throw it }
        }
    }


    // region PooledStream

    internal abstract class PooledStream<T>(
        @JvmField
        protected val api: T,
    ) : Closeable {

        /**
         * Reads up to the [length] bytes of data.
         *
         * @param buffer the buffer into which bytes are to be transferred
         * @param offset the start offset in [buffer] at which the data is written
         * @param length the maximum number of bytes to be read
         *
         * @return number of bytes read
         *  or `-1` if the given position is greater than or equal to the data size.
         *
         * @throws IOException if the data can't be read
         * @throws IndexOutOfBoundsException if the [offset] or [length] are invalid
         *
         * @see java.io.InputStream.read
         * @see java.io.RandomAccessFile.read
         * @see java.nio.channels.FileChannel.read
         */
        @Throws(IOException::class)
        abstract fun read(buffer: ByteArray, offset: Int, length: Int): Int

        /** The read already has its result, which a failed cleanup must not replace. */
        fun closeAfterRead() {
            try {
                close()
            } catch (e: IOException) {
                LOGGER?.invoke("Failed to close a pooled stream", e)
            }
        }

        open fun read(buffer: ByteBuffer): Int =
            buffer.readViaArray { bytes, offset, length -> read(bytes, offset, length) }

        /**
         * Skips over and discards [length] bytes of data from this stream.
         * The [skip] method may, for a variety of reasons, end up skipping over some smaller
         * number of bytes, possibly 0.
         *
         * @param length the number of bytes to be skipped
         *
         * @return the actual number of bytes skipped, possibly 0
         *
         * @throws IOException if an I/O error occurs.
         *
         * @see java.io.InputStream.skip
         * @see java.io.RandomAccessFile.skipBytes
         * @see skipFully
         */
        @Throws(IOException::class)
        open fun skip(length: Long): Long = 0

        /**
         * Skips over and discards exactly [length] bytes of data from this stream.
         *
         * @param length the number of bytes to be skipped. Should be positive.
         *
         * @throws IOException if an I/O error occurs, or the end of stream reached.
         *
         * @see skip
         * @see java.io.InputStream.skip
         * @see java.io.RandomAccessFile.skipBytes
         */
        @Throws(IOException::class)
        fun skipFully(length: Long) {
            check(length >= 0L) { "Length must be positive: $length" }
            var toSkip = length
            while (toSkip > 0L) {
                val skipped = skip(toSkip)
                if (skipped == 0L) {
                    // A zero skip is legal before EOF. A blocking discard read decides
                    // whether bytes are still available without polling the same skip.
                    discardFully(toSkip)
                    return
                }
                if (skipped !in 0L..toSkip) {
                    throw IOException("Invalid skip count: $skipped")
                }
                toSkip -= skipped
            }
        }

        protected open fun discardFully(length: Long) {
            val scratch = ByteArray(min(length, DEFAULT_BUFFER_SIZE.toLong()).toInt())
            discardFully(length, scratch.size) { read(scratch, 0, it) }
        }

        protected inline fun discardFully(length: Long, capacity: Int, read: (Int) -> Int) {
            var remaining = length
            while (remaining > 0) {
                val requested = min(remaining, capacity.toLong()).toInt()
                val count = read(requested)
                if (count !in 1..requested) {
                    throw when (count) {
                        -1 -> EOFException("End of stream with $remaining bytes left to skip")
                        0 -> IOException("Blocking stream made no progress while skipping")
                        else -> IOException("Invalid discard read count: $count")
                    }
                }
                remaining -= count
            }
        }
    }

    private class PooledInputStream(api: InputStream) : PooledStream<InputStream>(api) {

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = api.read(buffer, offset, length)
            return if (count == 0 && length > 0) readOne(buffer, offset) else count
        }

        /**
         * A broken stream can return nothing from a bulk read. Its one-byte read has no such
         * answer: it waits for a byte or reports the end.
         */
        private fun readOne(buffer: ByteArray, offset: Int): Int {
            val byte = api.read()
            if (byte < 0) return -1
            buffer[offset] = byte.toByte()
            return 1
        }

        override fun skip(length: Long): Long =
            api.skip(length)

        override fun close() {
            api.close()
        }
    }

    private class PooledDataInput(api: DataInput) : PooledStream<DataInput>(api) {

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            api.readFully(buffer, offset, length)
            return length
        }

        override fun skip(length: Long): Long {
            if (length <= 0) {
                return 0L
            }
            val len = if (length >= Int.MAX_VALUE) Int.MAX_VALUE else length.toInt()
            return api.skipBytes(len).toLong()
        }

        override fun close() {
            (api as? AutoCloseable)?.close()
        }
    }

    private class PooledByteChannel(api: ReadableByteChannel) :
        PooledStream<ReadableByteChannel>(api) {

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            api.read(ByteBuffer.wrap(buffer, offset, length))

        override fun read(buffer: ByteBuffer): Int = api.read(buffer)

        override fun discardFully(length: Long) {
            // Seeking takes three position calls and a read. Keep short gaps on the plain loop.
            val remaining = if (length > 4L * DEFAULT_BUFFER_SIZE) {
                seekFilePrefix(length)
            } else {
                length
            }
            val scratch = ByteBuffer.allocate(min(remaining, DEFAULT_BUFFER_SIZE.toLong()).toInt())
            discardFully(remaining, scratch.capacity()) {
                scratch.clearCompat()
                scratch.limitCompat(it)
                api.read(scratch)
            }
        }

        private fun seekFilePrefix(length: Long): Long {
            val file = api as? FileChannel ?: return length
            val start = file.probePosition() ?: return length
            if (length > Long.MAX_VALUE - start) {
                throw EOFException("Cannot skip $length bytes from channel position $start")
            }
            val last = start + length - 1
            file.position(last)
            val reached = file.position()
            if (reached !in start..last) {
                throw IOException("Channel moved to $reached while seeking from $start to $last")
            }
            // Seeking can succeed past EOF. Read at least the last skipped byte to prove it exists.
            return last - reached + 1
        }

        private fun FileChannel.probePosition(): Long? = try {
            position()
        } catch (e: IOException) {
            if (!isOpen || Thread.currentThread().isInterrupted) throw e
            null // A FileChannel can wrap a pipe. The cursor query did not consume bytes.
        }

        override fun close() {
            api.close()
        }
    }

    // endregion PooledStream


    // region StreamFactory

    internal interface StreamFactory<T> {

        /**
         * The size of the data stream in bytes.
         * Not necessarily the full size of the underlying data source.
         */
        val size: Long

        /**
         * Opens new [PooledStream]
         */
        @Throws(IOException::class)
        operator fun invoke(): PooledStream<T>
    }

    internal class InputStreamFactory(
        override val size: Long,
        private val factory: () -> InputStream,
    ) : StreamFactory<InputStream> {

        override fun invoke(): PooledStream<InputStream> = PooledInputStream(factory())
    }

    internal class DataInputFactory(
        override val size: Long,
        private val factory: () -> DataInput,
    ) : StreamFactory<DataInput> {

        override fun invoke(): PooledStream<DataInput> = PooledDataInput(factory())
    }

    internal class ByteChannelFactory(
        override val size: Long,
        private val factory: () -> ReadableByteChannel,
    ) : StreamFactory<ReadableByteChannel> {

        override fun invoke(): PooledStream<ReadableByteChannel> = PooledByteChannel(factory())
    }

    // endregion StreamFactory
}
