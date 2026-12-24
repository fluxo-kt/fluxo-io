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
            { RandomAccessFileRadAccessor(BufferingFile(it)) },
        ).asList()
    }


    @Test
    fun fileExists() {
        assertFailsWith<FileNotFoundException> {
            factory(File("/does/not/exist"))
        }
    }

    /**
     * A caller can pass a subclass that keeps its own cursor and buffer. Reads are right only if
     * the source uses the overridden members and never the cursor underneath.
     */
    private class BufferingFile(file: File) : RandomAccessFile(file, "r") {
        private val window = ByteArray(16)
        private var windowStart = 0L
        private var windowSize = 0
        private var cursor = 0L

        override fun seek(pos: Long) {
            cursor = pos
        }

        override fun getFilePointer(): Long = cursor

        override fun read(): Int {
            if (cursor !in windowStart until windowStart + windowSize) {
                super.seek(cursor)
                windowStart = cursor
                windowSize = super.read(window, 0, window.size).coerceAtLeast(0)
                if (windowSize == 0) return -1
            }
            return window[(cursor++ - windowStart).toInt()].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var count = 0
            while (count < len) {
                val next = read()
                if (next == -1) return if (count == 0) -1 else count
                b[off + count++] = next.toByte()
            }
            return count
        }
    }
}
