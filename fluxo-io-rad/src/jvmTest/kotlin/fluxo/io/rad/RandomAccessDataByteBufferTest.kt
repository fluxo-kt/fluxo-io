package fluxo.io.rad

import fluxo.io.nio.flipCompat
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * Tests for [RadByteBufferAccessor].
 */
@RunWith(Parameterized::class)
internal class RadByteBufferAccessorTest(
    factory: (File) -> RandomAccessData,
) : AbstractRandomAccessDataTest(factory) {

    companion object {
        @JvmStatic
        @Parameters
        fun data() = arrayOf<(File) -> RandomAccessData>(
            { RadByteBufferAccessor(it.readBytes()) },
            { file ->
                val bytes = file.readBytes()
                RadByteBufferAccessor(
                    ByteBuffer.allocateDirect(bytes.size).also { it.put(bytes).flipCompat() },
                )
            },
            { RadByteBufferAccessor(it.inputStream().channel) },
            { RadByteBufferAccessor(it.inputStream().fd) },
            { RadByteBufferAccessor(RandomAccessFile(it, "r").channel) },
            { RadByteBufferAccessor(RandomAccessFile(it, "r").fd) },
        ).asList()
    }


    @Test
    fun fileExists() {
        assertFailsWith<FileNotFoundException> {
            RadByteBufferAccessor(File("/does/not/exist"))
        }
    }

}

internal class RadByteBufferAccessorResourceTest {

    @Test
    fun shareRetainsSharedResourcesUntilItCloses() {
        val closeCount = AtomicInteger()
        val bytes = byteArrayOf(1, 2, 3)
        val resource = AutoCloseable { closeCount.incrementAndGet() }
        val rad = RadByteBufferAccessor(ByteBuffer.wrap(bytes), 0, bytes.size, resource)
        val shared = rad.slice(1, 1).share()

        rad.close()
        assertEquals(0, closeCount.get())
        assertEquals(2, shared.readByteAt(0))

        shared.close()
        shared.close()
        rad.close()

        assertEquals(1, closeCount.get())
    }
}
