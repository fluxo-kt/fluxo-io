import fluxo.io.rad.RadByteArrayAccessor
import fluxo.io.rad.coroutines.asAsync
import fluxo.io.rad.kotlinx.io.asRawSource
import fluxo.io.rad.okio.source
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import okio.buffer

class ConsumerFloorTest {
    // Calls into the library's common API, so each consumer target's published artifact is
    // resolved and linked by the floor compiler, and run wherever the host can run it.
    @Test
    fun readsThroughThePublishedArtifact() {
        val data = ByteArray(64) { ((it * 31 + 7) and 0xFF).toByte() }
        val rad = RadByteArrayAccessor(data)
        val out = ByteArray(8)
        rad.readFully(out, position = 10)
        assertContentEquals(data.copyOfRange(10, 18), out)
    }

    @Test
    fun readsThroughThePublishedAdapters() {
        val data = ByteArray(64) { it.toByte() }
        val rad = RadByteArrayAccessor(data)
        val expected = data.copyOfRange(60, 64)
        assertContentEquals(expected, rad.source(60L).buffer().readByteArray())
        assertContentEquals(expected, rad.asRawSource(60L).buffered().readByteArray())
    }

    @Test
    fun readsThroughThePublishedCoroutinesModule() = runTest {
        val out = ByteArray(4)
        RadByteArrayAccessor(ByteArray(64) { it.toByte() }).asAsync().use { it.readFully(out, 60) }
        assertContentEquals(byteArrayOf(60, 61, 62, 63), out)
    }
}
