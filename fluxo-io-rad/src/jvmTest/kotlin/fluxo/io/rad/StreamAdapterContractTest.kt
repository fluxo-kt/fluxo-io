package fluxo.io.rad

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ReadOnlyBufferException
import java.nio.channels.FileChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
                assertEquals(0, stream.read(destination, 1, 0))
                assertEquals(-1, stream.read(destination, 0, 1))
            }
        }
    }
}
