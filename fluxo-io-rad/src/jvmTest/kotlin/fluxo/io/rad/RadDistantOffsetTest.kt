package fluxo.io.rad

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * Offsets that do not fit 32 bits. The marked bytes start at exactly 4 GiB, so an offset cut to an
 * `Int` anywhere on the way to the source reads the different bytes at the start of the file.
 * The file is sparse: no gigabytes are written.
 */
internal class RadDistantOffsetTest {

    @Rule
    @JvmField
    val temporary = TemporaryFolder()

    private val distant = 1L shl 32
    private val head = byteArrayOf(1, 2, 3, 4)
    private val tail = byteArrayOf(5, 6, 7, 8)

    private fun sparseFile(): File = temporary.newFile().also { file ->
        RandomAccessFile(file, "rw").use {
            it.write(head)
            it.seek(distant)
            it.write(tail)
        }
    }

    @Test
    fun everySourceReadsPastFourGigabytes() {
        val file = sparseFile()
        val sources = (FILE_FACTORIES - MAPPED_FILE).mapValues { (_, open) ->
            { open(file, 0L, null) }
        } + mapOf<String, () -> RandomAccessData>(
            "open" to { RandomAccessData.open(file) },
            "InputStream factory" to { StreamFactoryRadAccessor(file) },
            "DataInput factory" to {
                DataInputFactoryRadAccessor(file.length()) { DataInputStream(file.inputStream()) }
            },
            "ByteChannel factory" to {
                ByteChannelFactoryRadAccessor(file.length()) { FileChannel.open(file.toPath()) }
            },
        )
        for ((name, open) in sources) open().use { rad ->
            assertEquals(distant + 4, rad.size, name)
            assertEquals(7, rad.readByteAt(distant + 2), name)
            assertEquals(-1, rad.readByteAt(distant + 4), name)

            val array = ByteArray(6)
            assertEquals(4, rad.readFully(array, distant), name)
            assertContentEquals(tail + ByteArray(2), array, name)
            val buffer = ByteBuffer.allocate(2)
            assertEquals(2, rad.read(buffer, distant + 1), name)
            assertContentEquals(byteArrayOf(6, 7), buffer.array(), name)

            val slice = rad.slice(distant + 1, 2)
            assertContentEquals(byteArrayOf(6, 7), slice.readAllBytes(), name)
            val copy = ByteArrayOutputStream()
            assertEquals(2L, slice.transferTo(copy), name)
            assertContentEquals(byteArrayOf(6, 7), copy.toByteArray(), name)

            // Back to the start: a source with a cursor must not stay at the distant position.
            assertContentEquals(head, rad.readFrom(0, 4), name)
        }
    }

    @Test
    fun aMappingSelectsADistantRange() {
        RadByteBufferAccessor(sparseFile(), offset = distant).use {
            assertContentEquals(tail, it.readAllBytes())
        }
    }

    @Test
    fun streamSkipsPastFourGigabytes() {
        RandomAccessData.open(sparseFile()).use { rad ->
            val stream = rad.asInputStream()
            assertEquals(Int.MAX_VALUE, stream.available())
            assertEquals(distant, stream.skip(distant))
            assertEquals(5, stream.read())
            assertEquals(3, stream.available())
        }
    }
}
