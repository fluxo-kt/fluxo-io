package fluxo.io.rad.kotlinx.io

import fluxo.io.rad.RandomAccessData
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class RadPathTest {

    @Test
    fun opensAFileByItsKotlinxPath() {
        val bytes = ByteArray(300) { it.toByte() }
        val path = Path(SystemTemporaryDirectory, "fluxo-io-${Random.nextLong().toULong()}.bin")
        SystemFileSystem.sink(path).buffered().use { it.write(bytes) }
        try {
            RandomAccessData.open(path).use { rad ->
                assertContentEquals(bytes.copyOfRange(250, 260), rad.readFrom(250L, 10))
                assertContentEquals(
                    bytes.copyOfRange(290, 300), rad.asRawSource(290L).buffered().readByteArray(),
                )
            }
        } finally {
            SystemFileSystem.delete(path)
        }
        assertFailsWith<fluxo.io.IOException> { RandomAccessData.open(path) }
    }
}
