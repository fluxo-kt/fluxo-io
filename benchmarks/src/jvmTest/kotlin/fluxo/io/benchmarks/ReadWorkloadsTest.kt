package fluxo.io.benchmarks

import java.io.File
import java.nio.ByteBuffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Sources can be compared only when each one does the same work. */
class ReadWorkloadsTest {
    private val data = DataFile(null, 300_000)
    private val output = File.createTempFile("fluxo-io-benchmark-copy", ".bin")

    @AfterTest
    fun delete() {
        data.delete()
        output.delete()
    }

    @Test
    fun everySourceReadsTheWholeFile() {
        for (source in Source.entries) {
            assertEquals(data.bytes.size, ReadWorkloads.readAll(source, data), "$source")
        }
    }

    @Test
    fun everySourceCopiesTheSameBytes() {
        for (source in Source.entries) for (target in CopyTarget.entries) {
            val copied = ReadWorkloads.copy(source, data, output, target, bufferSize = 8192)
            assertEquals(data.bytes.size.toLong(), copied, "$source to $target")
            assertContentEquals(data.bytes, output.readBytes(), "$source to $target")
        }
    }

    @Test
    fun everySourceReadsTheSameAmountAtRandomPositions() {
        val size = 8192
        val positions = ReadWorkloads.randomPositions(data.bytes.size)
        val expected = positions.sumOf { minOf(size.toLong(), data.bytes.size - it) }
        for (source in Source.entries) {
            val array = ReadWorkloads.readAt(source, data, positions, ByteArray(size))
            assertEquals(expected, array, "$source into an array")
            val buffer = ByteBuffer.allocateDirect(size)
            val direct = ReadWorkloads.readAt(source, data, positions, buffer)
            assertEquals(expected, direct, "$source into a direct buffer")
        }
    }
}
