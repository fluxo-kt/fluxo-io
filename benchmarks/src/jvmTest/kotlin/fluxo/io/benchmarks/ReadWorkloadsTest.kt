package fluxo.io.benchmarks

import java.io.File
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Sources can be compared only when each one does the same work. */
class ReadWorkloadsTest {
    // Cross a generation block and end on a partial one.
    private val fileSize = 300_000

    @Test
    fun everySourceReadsTheWholeFile() {
        for (source in Source.entries) source.prepare(fileSize).use { data ->
            assertEquals(fileSize, ReadWorkloads.readAll(data), "$source")
        }
    }

    @Test
    fun everySourceCopiesTheSameBytes() {
        val expected = Source.BYTE_ARRAY.prepare(fileSize).use { input ->
            input.open().use { it.readAllBytes() }
        }
        val output = File.createTempFile("fluxo-io-benchmark-copy", ".bin")
        try {
            for (source in Source.entries) source.prepare(fileSize).use { data ->
                for (target in CopyTarget.entries) {
                    val copied = ReadWorkloads.copy(data, output, target, bufferSize = 8192)
                    assertEquals(fileSize.toLong(), copied, "$source to $target")
                    assertContentEquals(expected, output.readBytes(), "$source to $target")
                }
            }
        } finally {
            output.delete()
        }
    }

    @Test
    fun everySourceHandlesShortReadsAndSeeksBack() {
        val size = 8192
        // A short read between full ones exposes a stale buffer limit without replaying a trial.
        val end = fileSize.toLong()
        val positions = longArrayOf(end - size, end - 1, 0, end - size + 1, 1)
        val expected = 4L * size
        for (source in Source.entries) source.prepare(fileSize).use { data ->
            val array = ReadWorkloads.readAt(data, positions, ByteArray(size))
            assertEquals(expected, array, "$source into an array")
            val buffer = ByteBuffer.allocateDirect(size)
            val direct = ReadWorkloads.readAt(data, positions, buffer)
            assertEquals(expected, direct, "$source into a direct buffer")
        }
    }
}
