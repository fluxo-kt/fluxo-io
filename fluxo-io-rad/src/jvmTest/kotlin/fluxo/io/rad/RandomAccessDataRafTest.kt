package fluxo.io.rad

import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Tests for [RandomAccessFileRadAccessor].
 */
@RunWith(Parameterized::class)
internal class RandomAccessDataRafTest(
    factory: (File) -> RandomAccessData,
) : AbstractRandomAccessDataTest(factory) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters
        fun data() = arrayOf<(File) -> RandomAccessData>(
            { RandomAccessFileRadAccessor(it) },
            { RandomAccessFileRadAccessor(RandomAccessFile(it, "rw")) },
        ).asList()
    }


    @Test
    fun fileExists() {
        assertFailsWith<FileNotFoundException> {
            factory(File("/does/not/exist"))
        }
    }

    @Test
    fun truncationReportsEofInsideAnOpenSlice() {
        val slice = rad.slice(1L, 3L)
        RandomAccessFile(tempFile, "rw").use { it.setLength(2L) }
        val destination = byteArrayOf(41, 42)

        assertEquals(1, slice.read(destination, 0L))
        assertEquals(-1, slice.read(destination, 1L))
        assertContentEquals(byteArrayOf(1, 42), destination)
        assertEquals(-1, slice.readByteAt(1L))
        assertFailsWith<EOFException> { slice.readFully(destination, 0L) }
    }

    @Test
    fun creationBoundaries() {
        val emptyFile = File.createTempFile("tempFile123", "tmp").apply { deleteOnExit() }
        assertEmptyRad(RandomAccessFileRadAccessor(emptyFile))
        assertEmptyRad(RandomAccessFileRadAccessor(emptyFile, 0, 0))

        assertEmptyRad(RandomAccessFileRadAccessor(tempFile, BYTES.size.toLong()))
        assertEmptyRad(RandomAccessFileRadAccessor(tempFile, BYTES.size.toLong(), 0L))

        assertIOB { RandomAccessFileRadAccessor(tempFile, -1, 0) }
        assertIOB { RandomAccessFileRadAccessor(tempFile, -1, 1) }
        assertIOB { RandomAccessFileRadAccessor(tempFile, 0, -2) }
        assertIOB { RandomAccessFileRadAccessor(tempFile, 1, -2) }
        assertIOB { RandomAccessFileRadAccessor(tempFile, BYTES.size + 1L) }
        assertIOB { RandomAccessFileRadAccessor(tempFile, BYTES.size.toLong(), 1L) }
        assertIOB { RandomAccessFileRadAccessor(tempFile, BYTES.size + 1L, 1L) }
        assertIOB { RandomAccessFileRadAccessor(tempFile, 0L, BYTES.size + 1L) }
    }
}
