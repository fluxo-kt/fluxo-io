package fluxo.io.rad

import fluxo.io.IOException
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [asSeekableByteChannel] must answer as a read-only [FileChannel] of the same bytes does. */
internal class RadSeekableByteChannelViewTest {

    private val data = ByteArray(3000) { (it * 31 + 7).toByte() }
    private val file = File.createTempFile("rad", "channel").apply { writeBytes(data) }

    @AfterTest
    fun deleteFile() {
        file.delete()
    }

    /** The outcome of one call, comparable across channels: its value, or the type it threw. */
    private fun outcome(call: () -> Any?): Any? =
        runCatching(call).getOrElse { it.javaClass.name }

    private fun step(channel: SeekableByteChannel, random: Random): List<Any?> =
        when (random.nextInt(8)) {
            0 -> listOf("size", outcome { channel.size() })
            1 -> {
                val source = ByteBuffer.allocate(random.nextInt(3))
                listOf("write", outcome { channel.write(source) })
            }
            2 -> listOf("truncate", outcome { channel.truncate(random.nextLong(4000)) })
            3 -> {
                val to = random.nextLong(-5, 4000)
                listOf("position $to", outcome { channel.position(to) === channel })
            }
            else -> {
                val capacity = random.nextInt(900)
                val target = when {
                    random.nextBoolean() -> ByteBuffer.allocate(capacity)
                    else -> ByteBuffer.allocateDirect(capacity)
                }
                val from = random.nextInt(capacity + 1)
                (target as java.nio.Buffer).position(from)
                val count = outcome { channel.read(target) }
                val at = target.position()
                (target as java.nio.Buffer).clear()
                val content = ByteArray(capacity).also(target::get).toList()
                listOf("read $from..$capacity", count, at, content)
            }
        } + outcome { channel.position() }

    @Test
    fun randomCallsMatchAFileChannel() {
        val sources = listOf(
            "file" to { RandomAccessData.open(file) },
            "array" to { RadByteArrayAccessor(data) },
            "mapped" to { RadByteBufferAccessor(file) },
            "stream" to { StreamFactoryRadAccessor(data.size.toLong()) { file.inputStream() } },
        )
        for ((name, open) in sources) {
            open().use { rad ->
                for (seed in 1..60) {
                    FileChannel.open(file.toPath(), StandardOpenOption.READ).use { expected ->
                        val actual = rad.asSeekableByteChannel()
                        val expectedCalls = Random(seed)
                        val actualCalls = Random(seed)
                        repeat(40) { index ->
                            if (index == 36) {
                                expected.close()
                                actual.close()
                                assertFalse(actual.isOpen)
                            }
                            assertEquals(
                                step(expected, expectedCalls), step(actual, actualCalls),
                                "$name seed=$seed step=$index",
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun channelsAreIndependentAndLeaveTheDataOpen() {
        RandomAccessData.open(file).use { rad ->
            val slice = rad.slice(10L, 20L)
            val first = slice.asSeekableByteChannel()
            val second = slice.asSeekableByteChannel()
            assertEquals(20L, first.size())
            assertEquals(5, first.read(ByteBuffer.allocate(5)))
            assertEquals(0L, second.position())
            first.close()
            first.close()
            val target = ByteBuffer.allocate(100)
            assertEquals(20, second.read(target))
            assertContentEquals(data.copyOfRange(10, 30), target.array().copyOf(20))
            assertTrue(second.isOpen)
            assertContentEquals(data, rad.readAllBytes())
        }
    }

    @Test
    fun closedDataNeverReads() {
        val rad = RandomAccessData.open(file)
        val channel = rad.asSeekableByteChannel()
        rad.close()
        assertFailsWith<IOException> { channel.read(ByteBuffer.allocate(1)) }
        assertFailsWith<IOException> { rad.asSeekableByteChannel() }
    }
}
