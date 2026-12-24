package fluxo.io.rad

import fluxo.io.JAVA_9_PLUS
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ReadOnlyBufferException
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test

internal class StreamAdapterContractTest {
    @Test
    fun readOnlyDestinationDoesNotOpenAChannel() {
        val file = File.createTempFile("rad-readonly", "tmp")
        try {
            file.writeBytes(byteArrayOf(57))
            var opened = 0
            ByteChannelFactoryRadAccessor(1) {
                opened++
                FileChannel.open(file.toPath())
            }.use { rad ->
                val destination = ByteBuffer.allocate(2).asReadOnlyBuffer()
                assertFailsWith<ReadOnlyBufferException> { rad.read(destination, 0) }
                assertEquals(0, destination.position())
                assertEquals(-1, rad.read(destination, 1))
                assertEquals(0, opened)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun channelSkipPreservesItsOriginAndChecksPhysicalEof() {
        val file = File.createTempFile("rad-seek-origin", "tmp")
        val origin = 3L
        val gap = 64 * 1024L
        try {
            RandomAccessFile(file, "rw").use { writer ->
                writer.seek(origin + gap)
                writer.write(byteArrayOf(57, 91))
                ByteChannelFactoryRadAccessor(gap + 2) {
                    FileChannel.open(file.toPath()).position(origin)
                }.use { rad ->
                    assertEquals(57, rad.readByteAt(gap))
                    writer.setLength(gap)
                    assertFailsWith<EOFException> { rad.readByteAt(gap) }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun negativeCapacityFailsBeforeOpeningAStream() {
        assertFailsWith<IllegalArgumentException> {
            StreamFactoryRadAccessor(8, maxPoolSize = -1) { error("Opened a stream") }.close()
        }
    }

    @Test
    fun zeroSkipCanStillReadAndDetectTruncation() {
        for (partialSkip in booleanArrayOf(false, true)) {
            StreamFactoryRadAccessor(8, maxPoolSize = 0) {
                object : ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) {
                    override fun skip(n: Long): Long =
                        if (partialSkip && pos == 0) super.skip(1) else 0
                }
            }.use { rad ->
                assertEquals(4, rad.readByteAt(3))
                assertFailsWith<EOFException> { rad.readByteAt(5) }
            }
        }
    }

    /** `InputStream.read()` must block for a byte, so it tells an empty bulk read from the end. */
    @Test
    fun emptyBulkReadCanStillReadAndDetectTheEnd() {
        val source = byteArrayOf(91, 0, -1, 43)
        for (poolSize in intArrayOf(0, 1)) {
            StreamFactoryRadAccessor(6, maxPoolSize = poolSize) {
                object : ByteArrayInputStream(source) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int = 0
                    override fun skip(n: Long): Long = 0
                }
            }.use { rad ->
                assertContentEquals(source, rad.readFrom(0, 4))
                assertEquals(43, rad.readByteAt(3))
                assertFailsWith<EOFException> { rad.readAllBytes() }
            }
        }
    }

    /** The bytes were delivered: a stream that cannot close must not take them back. */
    @Test
    fun failingToCloseAPooledStreamKeepsTheReadResult() {
        val source = byteArrayOf(91, 13, -1, 43)
        for (poolSize in intArrayOf(0, 1)) {
            val rad = StreamFactoryRadAccessor(4, maxPoolSize = poolSize) {
                object : ByteArrayInputStream(source) {
                    override fun close() = throw IOException("cannot close")
                }
            }
            assertEquals(255, rad.readByteAt(2), "pool=$poolSize")
            assertEquals(91, rad.readByteAt(0), "evicts the first stream, pool=$poolSize")
            assertEquals(43, rad.readByteAt(3), "closes at the end, pool=$poolSize")
        }
    }

    /** The declared length is the range, whatever the stream really holds. */
    @Test
    fun declaredLengthBoundsTheStream() {
        val source = byteArrayOf(91, 13, -1, 43)
        StreamFactoryRadAccessor(2) { source.inputStream() }.use { rad ->
            assertContentEquals(byteArrayOf(91, 13), rad.readAllBytes())
            assertEquals(-1, rad.readByteAt(2))
        }
        StreamFactoryRadAccessor(6) { source.inputStream() }.use { rad ->
            assertEquals(43, rad.readByteAt(3))
            assertFailsWith<EOFException> { rad.readAllBytes() }
        }
    }

    /** One pooled stream serves forward, backward, empty and final reads with the right bytes. */
    @Test
    fun pooledStreamKeepsBytesAcrossForwardAndBackwardReads() {
        val source = byteArrayOf(3, -1, 0, 40, -128, 5, 99, 17)
        for (poolSize in intArrayOf(0, 1, 15)) {
            StreamFactoryRadAccessor(8, maxPoolSize = poolSize) { source.inputStream() }.use {
                for ((from, length) in listOf(0 to 1, 3 to 3, 0 to 8, 6 to 2, 2 to 0, 7 to 1)) {
                    assertContentEquals(
                        source.copyOfRange(from, from + length),
                        it.readFrom(from.toLong(), length), "pool=$poolSize from=$from",
                    )
                }
            }
        }
    }

    @Test
    fun evictionDoesNotHoldThePoolLockWhileClosingAStream() {
        val first = AtomicBoolean(true)
        val evictionStarted = CountDownLatch(1)
        val finishEviction = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        val rad = StreamFactoryRadAccessor(8, maxPoolSize = 1) {
            val waitOnClose = first.getAndSet(false)
            object : ByteArrayInputStream(ByteArray(8) { it.toByte() }) {
                override fun close() {
                    if (waitOnClose) {
                        evictionStarted.countDown()
                        finishEviction.await()
                    }
                }
            }
        }
        try {
            assertEquals(5, rad.readByteAt(5))
            val evict = workers.submit<Int> { rad.readByteAt(0) }
            assertTrue(evictionStarted.await(5, TimeUnit.SECONDS))
            assertEquals(1, workers.submit<Int> { rad.readByteAt(1) }.get(5, TimeUnit.SECONDS))
            finishEviction.countDown()
            assertEquals(0, evict.get(5, TimeUnit.SECONDS))
        } finally {
            finishEviction.countDown()
            rad.close()
            workers.shutdownNow()
        }
    }

    @Test
    fun streamValidatesArgumentsEvenAtEof() {
        RadByteArrayAccessor(byteArrayOf(7)).use { rad ->
            rad.asInputStream().use { stream ->
                val destination = ByteArray(1)
                assertFailsWith<IndexOutOfBoundsException> { stream.read(destination, 1, 1) }
                assertEquals(7, stream.read())
                assertFailsWith<IndexOutOfBoundsException> { stream.read(destination, 0, -1) }
                assertFailsWith<IndexOutOfBoundsException> { stream.read(destination, 2, 0) }
                assertFailsWith<NullPointerException> { stream.read(null) }
                assertFailsWith<NullPointerException> { stream.read(null, 0, 1) }
                assertEquals(0, stream.read(destination, 1, 0))
                assertEquals(-1, stream.read(destination, 0, 1))
            }
        }
    }

    @Test
    fun streamCursorAndMarkAreIndependentAndRelativeToTheSlice() {
        RadByteArrayAccessor(byteArrayOf(91, 13, -1, 43, 69, 94)).use { rad ->
            val view = rad.slice(1, 5).slice(1, 3)
            val first = view.asInputStream()
            val second = view.asInputStream()

            assertTrue(first.markSupported())
            assertEquals(3, first.available())
            assertEquals(0L, first.skip(-1))
            assertEquals(0L, first.skip(0))
            assertEquals(255, first.read())
            first.mark(0)
            assertEquals(1L, first.skip(1))
            assertEquals(69, first.read())
            assertEquals(-1, first.read())
            assertEquals(-1, first.read())
            first.reset()
            assertEquals(43, first.read())
            assertEquals(1L, first.skip(Long.MAX_VALUE))
            assertEquals(0L, first.skip(1))
            assertEquals(0, first.available())
            assertEquals(255, second.read())
            assertEquals(-1, view.slice(1, 0).asInputStream().read())
        }
    }

    @Test
    fun streamBulkReadsRespectDestinationAndSliceBounds() {
        RadByteArrayAccessor(byteArrayOf(91, 13, -1, 43, 69, 94)).use { rad ->
            val stream = rad.slice(1, 4).asInputStream()
            val destination = ByteArray(7) { 75 }
            assertEquals(0, stream.read(destination, 1, 0))
            assertEquals(1L, stream.skip(1))
            assertEquals(1, stream.read(destination, 2, 1))
            assertEquals(2, stream.read(destination, 3, 4))
            assertContentEquals(byteArrayOf(75, 75, -1, 43, 69, 75, 75), destination)
            assertEquals(-1, stream.read(destination))
        }
    }

    @Test
    fun streamBulkConsumersReadOnlyTheView() {
        val expected = byteArrayOf(13, -1, 43)
        RadByteArrayAccessor(byteArrayOf(91, 13, -1, 43, 69)).use { rad ->
            val view = rad.slice(1, 3)
            assertContentEquals(expected, view.asInputStream().readBytes())
            // These Java InputStream implementations use the adapter's virtual read methods.
            if (JAVA_9_PLUS) {
                assertContentEquals(expected, view.asInputStream().readAllBytes())
                assertContentEquals(expected, view.asInputStream().readNBytes(5))
                val sink = ByteArrayOutputStream()
                assertEquals(3L, view.asInputStream().transferTo(sink))
                assertContentEquals(expected, sink.toByteArray())
            }
        }
    }
}
