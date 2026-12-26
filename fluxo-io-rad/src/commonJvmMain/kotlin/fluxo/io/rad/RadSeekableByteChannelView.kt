@file:JvmMultifileClass
@file:JvmName("Rad")

package fluxo.io.rad

import androidx.annotation.RequiresApi
import fluxo.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import kotlin.concurrent.Volatile

/**
 * This data as a read-only [SeekableByteChannel], for JVM libraries that take one, such as the
 * archive readers of Apache Commons Compress. Every call returns a channel with its own position,
 * starting at `0`.
 *
 * The channel does not own the data: closing it leaves this data open, and closing this data makes
 * the channel's reads fail. Each read reaches the source, so buffer frequent tiny reads.
 *
 * @throws IOException if this data is already closed
 */
@RequiresApi(24)
@Throws(IOException::class)
public fun RandomAccessData.asSeekableByteChannel(): SeekableByteChannel =
    // The slice adds the closed check that `size` alone does not make.
    RadSeekableByteChannelView(slice(0L))

@RequiresApi(24)
private class RadSeekableByteChannelView(
    private val rad: RandomAccessData,
) : SeekableByteChannel {

    /** Guarded by this channel's monitor, so concurrent reads never return the same bytes twice. */
    private var position = 0L

    // Not guarded: `close` must not wait for a read in progress.
    @Volatile
    private var open = true

    @Synchronized
    override fun read(dst: ByteBuffer): Int {
        ensureOpen()
        // For an empty destination at the end of data, a channel answers 0 and the core -1.
        if (!dst.hasRemaining()) {
            return 0
        }
        val count = rad.read(dst, position)
        if (count > 0) {
            position += count
        }
        return count
    }

    @Synchronized
    override fun position(): Long {
        ensureOpen()
        return position
    }

    @Synchronized
    override fun position(newPosition: Long): SeekableByteChannel {
        ensureOpen()
        require(newPosition >= 0L) { "Negative position: $newPosition" }
        position = newPosition
        return this
    }

    override fun size(): Long {
        ensureOpen()
        return rad.size
    }

    override fun write(src: ByteBuffer): Int = failWrite()

    override fun truncate(size: Long): SeekableByteChannel = failWrite()

    override fun isOpen(): Boolean = open

    override fun close() {
        open = false
    }

    private fun failWrite(): Nothing {
        ensureOpen()
        throw NonWritableChannelException()
    }

    private fun ensureOpen() {
        if (!open) throw ClosedChannelException()
    }
}
