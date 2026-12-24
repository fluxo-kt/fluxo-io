package fluxo.io.rad

import androidx.test.platform.app.InstrumentationRegistry
import fluxo.io.nio.releaseCompat
import fluxo.io.setFluxoIoLogger
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A release that fails is only logged, and the memory then waits for the garbage collector, so
 * reads alone never show it. Only a device has Android's release methods.
 */
internal class AndroidBufferReleaseTest {
    @Rule
    @JvmField
    val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().context.cacheDir)

    private val failures = ArrayList<String>()

    private fun collectingFailures(block: () -> Unit) {
        setFluxoIoLogger { message, e -> failures += "$message: $e ${e?.suppressed?.toList()}" }
        try {
            block()
        } finally {
            setFluxoIoLogger { _, _ -> }
        }
        assertEquals(emptyList(), failures)
    }

    private fun isMapped(file: File): Boolean =
        File("/proc/self/maps").useLines { lines -> lines.any { file.name in it } }

    @Test
    fun closingAMappedFileUnmapsItAtOnce() = collectingFailures {
        val payload = ByteArray(10_000) { (it * 31 + 7).toByte() }
        val file = temporary.newFile().also { it.writeBytes(payload) }
        // The offset is not page aligned, so the mapping starts before the data.
        val rad = RadByteBufferAccessor(file, offset = 4099)
        val shared = rad.share()
        rad.close()
        assertTrue(isMapped(file), "a shared handle still owns the mapping")
        assertContentEquals(payload.copyOfRange(4099, payload.size), shared.readAllBytes())
        shared.close()
        assertFalse(isMapped(file), "the last handle must unmap the file")
    }

    @Test
    fun aDirectBufferIsReleased() = collectingFailures {
        ByteBuffer.allocateDirect(1 shl 16).releaseCompat()
    }
}
