package fluxo.io.rad

import fluxo.io.nio.limitCompat
import fluxo.io.nio.positionCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousFileChannel
import java.nio.channels.ClosedChannelException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * Factories that take a source the caller already opened. Ownership moves only when the factory
 * returns: after a rejected range the caller still has a working source to use or close.
 */
internal class RadPassedSourceTest {

    @Rule
    @JvmField
    val temporary = TemporaryFolder()

    private val bytes = byteArrayOf(10, 20, 30, 40, 50, 60)

    /** A caller's source, and the factory call under test. [REST_OF_MAPPING] asks for the rest. */
    private class Passed(
        val isOpen: () -> Boolean,
        val open: (offset: Long, size: Int) -> RandomAccessData,
    )

    private fun Int.asSize() = if (this == REST_OF_MAPPING) REST_OF_DATA else toLong()

    /** Each source arrives with its cursor moved: positions must never depend on it. */
    @Suppress("DEPRECATION")
    private val sources: Map<String, (File) -> Passed> = mapOf(
        "FileChannel" to {
            val channel = it.inputStream().channel.position(3)
            Passed(channel::isOpen) { o, s -> RadFileChannelAccessor(channel, o, s.asSize()) }
        },
        "FileChannel of a stream" to {
            val stream = it.inputStream().apply { channel.position(3) }
            Passed(stream.channel::isOpen) { o, s ->
                RadFileChannelAccessor(stream, o, s.asSize())
            }
        },
        "FileChannel of a descriptor" to {
            val stream = it.inputStream().apply { channel.position(3) }
            Passed(stream.fd::valid) { o, s -> RadFileChannelAccessor(stream.fd, o, s.asSize()) }
        },
        "SeekableByteChannel" to {
            val channel = it.inputStream().channel.position(3)
            Passed(channel::isOpen) { o, s ->
                RadSeekableByteChannelAccessor(channel, o, s.asSize())
            }
        },
        "SeekableByteChannel of a stream" to {
            val stream = it.inputStream().apply { channel.position(3) }
            Passed(stream.channel::isOpen) { o, s ->
                RadSeekableByteChannelAccessor(stream, o, s.asSize())
            }
        },
        "SeekableByteChannel of a descriptor" to {
            val stream = it.inputStream().apply { channel.position(3) }
            Passed(stream.fd::valid) { o, s ->
                RadSeekableByteChannelAccessor(stream.fd, o, s.asSize())
            }
        },
        "mapped FileChannel" to {
            val channel = it.inputStream().channel.position(3)
            Passed(channel::isOpen) { o, s -> RadByteBufferAccessor(channel, o, s) }
        },
        "mapped stream" to {
            val stream = it.inputStream().apply { channel.position(3) }
            Passed(stream.channel::isOpen) { o, s -> RadByteBufferAccessor(stream, o, s) }
        },
        "mapped descriptor" to {
            val stream = it.inputStream().apply { channel.position(3) }
            Passed(stream.fd::valid) { o, s -> RadByteBufferAccessor(stream.fd, o, s) }
        },
        "RandomAccessFile" to {
            val file = RandomAccessFile(it, "r").apply { seek(3) }
            Passed(file.fd::valid) { o, s -> RandomAccessFileRadAccessor(file, o, s.asSize()) }
        },
        "AsynchronousFileChannel" to {
            val channel = AsynchronousFileChannel.open(it.toPath())
            Passed(channel::isOpen) { o, s ->
                if (s == REST_OF_MAPPING) RadAsyncFileChannelAccessor(channel, o)
                else RadAsyncFileChannelAccessor(channel, o, s.asSize())
            }
        },
    )

    private fun forEachSource(check: (name: String, passed: Passed) -> Unit) {
        for ((name, pass) in sources) {
            check(name, pass(temporary.newFile().also { it.writeBytes(bytes) }))
        }
    }

    private fun assertRange(expected: ByteArray, offset: Long, size: Int) =
        forEachSource { name, passed ->
            passed.open(offset, size).use {
                assertEquals(expected.size.toLong(), it.size, name)
                assertContentEquals(expected, it.readAllBytes(), name)
            }
        }

    @Test
    fun theRangeStartsAtTheRequestedOffset() {
        assertRange(byteArrayOf(30, 40, 50), offset = 2, size = 3)
        assertRange(byteArrayOf(30, 40, 50, 60), offset = 2, size = REST_OF_MAPPING)
        assertRange(bytes, offset = 0, size = REST_OF_MAPPING)
        assertRange(byteArrayOf(), offset = 6, size = 0)
        assertRange(byteArrayOf(), offset = 6, size = REST_OF_MAPPING)
    }

    @Test
    fun theLastHandleClosesThePassedSource() = forEachSource { name, passed ->
        val data = passed.open(2, 3)
        val shared = data.slice(1, 2).share()
        data.close()
        assertTrue(passed.isOpen(), "$name: closed while a share is open")
        assertContentEquals(byteArrayOf(40, 50), shared.readAllBytes(), name)
        shared.close()
        assertFalse(passed.isOpen(), "$name: left open")
    }

    /**
     * The caller may close a channel it passed in. Reads then fail with the documented type, and
     * the message must not blame an interrupt that never happened.
     */
    @Test
    fun aChannelClosedByItsCallerFailsReadsAsClosed() {
        val file = temporary.newFile().also { it.writeBytes(bytes) }
        val channel = file.inputStream().channel
        RadFileChannelAccessor(channel).use { data ->
            channel.close()
            val reads = listOf<() -> Any>(
                { data.read(ByteArray(2)) },
                { data.read(ByteBuffer.allocate(2), 0) },
                { data.readByteAt(0) },
                { data.readAllBytes() },
                { data.transferTo(ByteArrayOutputStream()) },
            )
            for (read in reads) {
                val e = assertFailsWith<ClosedChannelException> { read() }
                assertContains(e.message.orEmpty(), "closed by its owner or by an interrupt")
            }
        }
    }

    @Test
    fun aRejectedRangeLeavesTheSourceToTheCaller() = forEachSource { name, passed ->
        val rejected =
            listOf(-1L to 0, 0L to -1, 7L to 0, 7L to REST_OF_MAPPING, 5L to 2)
        for ((offset, size) in rejected) {
            assertFailsWith<IndexOutOfBoundsException>("$name offset=$offset size=$size") {
                passed.open(offset, size).close()
            }
        }
        assertTrue(passed.isOpen(), "$name: closed by a rejected range")
        passed.open(1, 1).use { assertEquals(20, it.readByteAt(0), name) }
    }

    @Test
    fun buffersDefaultToTheirPositionAndLimit() {
        for (buffer in buffers()) {
            buffer.positionCompat(2)
            buffer.limitCompat(5)
            RadByteBufferAccessor(buffer).use {
                assertContentEquals(byteArrayOf(30, 40, 50), it.readAllBytes(), "$buffer")
            }
            assertEquals(2, buffer.position(), "$buffer: moved the caller's position")
            assertEquals(5, buffer.limit(), "$buffer: moved the caller's limit")
        }
    }

    @Test
    fun arraysAndBuffersEnforceTheirBounds() {
        val factories = buffers().map { buffer ->
            { offset: Int, size: Int -> RadByteBufferAccessor(buffer, offset, size) }
        } + { offset: Int, size: Int -> RadByteBufferAccessor(bytes, offset, size) }
        for (open in factories) {
            open(6, 0).use { assertContentEquals(byteArrayOf(), it.readAllBytes()) }
            open(4, 2).use { assertContentEquals(byteArrayOf(50, 60), it.readAllBytes()) }
            for ((offset, size) in listOf(-1 to 0, 0 to -1, 7 to 0, 5 to 2)) {
                assertFailsWith<IndexOutOfBoundsException>("offset=$offset size=$size") {
                    open(offset, size).close()
                }
            }
        }
    }

    private fun buffers(): List<ByteBuffer> =
        listOf(ByteBuffer.allocate(6), ByteBuffer.allocateDirect(6)).onEach {
            // Absolute puts leave the position at 0.
            for (i in bytes.indices) it.put(i, bytes[i])
        }
}
