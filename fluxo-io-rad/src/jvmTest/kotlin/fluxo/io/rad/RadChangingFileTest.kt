package fluxo.io.rad

import fluxo.io.IOException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * What an open handle shows while another writer changes its file. The size is fixed at open and
 * the bytes are live: a read never leaves the range, invents bytes or waits for more.
 */
internal class RadChangingFileTest {

    @Rule
    @JvmField
    val temporary = TemporaryFolder()

    private val bytes = byteArrayOf(91, 13, -1, 43)

    /**
     * Without mapped files: Java leaves the effect of a write on an existing mapping unspecified,
     * and touching a truncated mapping can fault the whole JVM.
     */
    private fun forEachLiveSource(
        check: (name: String, file: File, rad: RandomAccessData) -> Unit,
    ) {
        for ((name, open) in FILE_FACTORIES - MAPPED_FILE) {
            val file = newFile()
            open(file, 0L, null).use { check(name, file, it) }
        }
    }

    private fun newFile(): File = temporary.newFile().also { it.writeBytes(bytes) }

    @Test
    fun overwrittenBytesAreVisible() = forEachLiveSource { name, file, rad ->
        assertEquals(13, rad.readByteAt(1), name)
        RandomAccessFile(file, "rw").use {
            it.seek(1)
            it.write(77)
        }
        assertEquals(77, rad.readByteAt(1), name)
        assertContentEquals(byteArrayOf(91, 77, -1, 43), rad.readAllBytes(), name)
    }

    @Test
    fun appendedBytesStayOutsideTheRange() = forEachLiveSource { name, file, rad ->
        file.appendBytes(byteArrayOf(5, 6))
        assertEquals(4L, rad.size, name)
        assertContentEquals(bytes, rad.readAllBytes(), name)
        assertEquals(4, rad.read(ByteArray(6)), name)
        assertEquals(-1, rad.readByteAt(4), name)
        assertFailsWith<IndexOutOfBoundsException>(name) { rad.slice(0, 5) }
    }

    @Test
    fun truncationEndsReadsAndFailsThoseThatNeedEveryByte() = forEachLiveSource { name, file, rad ->
        val slice = rad.slice(1, 3)
        RandomAccessFile(file, "rw").use { it.setLength(2) }

        val destination = byteArrayOf(41, 42)
        assertEquals(1, slice.read(destination, 0), name)
        assertEquals(-1, slice.read(destination, 1), name)
        assertContentEquals(byteArrayOf(13, 42), destination, name)
        assertEquals(-1, slice.readByteAt(1), name)

        assertFailsWith<IOException>(name) { slice.readFully(ByteArray(3)) }
        assertFailsWith<IOException>(name) { slice.readAllBytes() }
        assertFailsWith<IOException>(name) { slice.transferTo(ByteArrayOutputStream()) }
    }

    /** An open file is the file, not its path. Windows refuses both steps, so it proves nothing. */
    @Test
    fun aDeletedOrReplacedPathLeavesOpenDataReadable() {
        for ((name, open) in FILE_FACTORIES) {
            val deleted = newFile()
            open(deleted, 0L, null).use { rad ->
                assumeTrue("cannot delete an open file here", deleted.delete())
                assertContentEquals(bytes, rad.readAllBytes(), name)
            }

            val replaced = newFile()
            open(replaced, 0L, null).use { rad ->
                val other = temporary.newFile().also { it.writeBytes(ByteArray(4)) }
                Files.move(other.toPath(), replaced.toPath(), StandardCopyOption.REPLACE_EXISTING)
                assertContentEquals(bytes, rad.readAllBytes(), name)
            }
        }
    }
}
