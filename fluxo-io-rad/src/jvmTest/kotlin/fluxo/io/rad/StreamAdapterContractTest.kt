package fluxo.io.rad

import java.io.ByteArrayInputStream
import java.io.EOFException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Test

internal class StreamAdapterContractTest {
    @Test
    fun negativeCapacityFailsBeforeOpeningAStream() {
        assertFailsWith<IllegalArgumentException> {
            StreamFactoryRadAccessor(8, maxPoolSize = -1) { error("Opened a stream") }.close()
        }
    }

    @Test
    fun zeroSkipCanStillReadAndDetectTruncation() {
        StreamFactoryRadAccessor(8, maxPoolSize = 0) {
            object : ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) {
                override fun skip(n: Long): Long = 0
            }
        }.use { rad ->
            assertEquals(4, rad.readByteAt(3))
            assertFailsWith<EOFException> { rad.readByteAt(5) }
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
