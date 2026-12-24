@file:OptIn(ExperimentalForeignApi::class)

package fluxo.io.rad

import fluxo.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import platform.posix.O_RDWR
import platform.posix.close
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputc
import platform.posix.getenv
import platform.posix.mkfifo
import platform.posix.open
import platform.posix.remove
import platform.posix.truncate

/** POSIX-only file kinds: none has a fixed size to read at positions. */
internal class PosixFileRadTest {

    /**
     * A FIFO is rejected. The test holds it open read-write itself, so a regression fails here
     * instead of hanging in an open that waits for a writer.
     */
    @Test
    fun fifoIsRejected() {
        val dir = getenv("TMPDIR")?.toKString()?.trimEnd('/') ?: "/tmp"
        val path = "$dir/fluxo-rad-fifo-" + Random.nextLong().toULong()
        assertEquals(0, mkfifo(path, FIFO_MODE.convert()))
        val holder = open(path, O_RDWR)
        try {
            assertTrue(holder >= 0, "cannot hold the FIFO open")
            assertFailsWith<IOException> { RandomAccessData.open(path) }
        } finally {
            close(holder)
            remove(path)
        }
    }

    /**
     * The file is extended without writing, so everything past the first bytes reads as zero. An
     * offset cut to 32 bits would read those first bytes instead.
     */
    @Test
    fun readsPastFourGigabytes() {
        val dir = getenv("TMPDIR")?.toKString()?.trimEnd('/') ?: "/tmp"
        val path = "$dir/fluxo-rad-distant-" + Random.nextLong().toULong()
        val distant = 1L shl 32
        val file = checkNotNull(fopen(path, "wb")) { "cannot create $path" }
        try {
            repeat(4) { fputc(7, file) }
            fclose(file)
            assertEquals(0, truncate(path, (distant + 4).convert()))
            RandomAccessData.open(path).use {
                assertEquals(distant + 4, it.size)
                assertContentEquals(ByteArray(4), it.readFrom(distant))
                assertContentEquals(ByteArray(4) { 7 }, it.readFrom(0, 4))
            }
        } finally {
            remove(path)
        }
    }

    /** A device reports size 0: opening it would silently read as empty data. */
    @Test
    fun deviceIsRejected() {
        assertFailsWith<IOException> { RandomAccessData.open("/dev/zero") }
    }
}

private const val FIFO_MODE = 0x180 // 0600
