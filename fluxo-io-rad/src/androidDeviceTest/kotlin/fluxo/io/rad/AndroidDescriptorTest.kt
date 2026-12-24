package fluxo.io.rad

import android.content.res.AssetFileDescriptor
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class AndroidDescriptorTest {
    @Rule
    @JvmField
    val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().context.cacheDir)

    @Test
    fun pathnameOpenReadsARegularFile() {
        val payload = byteArrayOf(91, 13, -1, 43)
        val file = temporary.newFile().also { it.writeBytes(payload) }
        RandomAccessData.open(file).use {
            assertContentEquals(payload, it.readAllBytes())
            // fdinfo exposes the kernel's close-on-exec flag without relying on the SDK field.
            val path = file.canonicalPath
            val descriptor = File("/proc/self/fd").listFiles().orEmpty().single { link ->
                runCatching { Os.readlink(link.path) }.getOrNull() == path
            }
            val flags = File("/proc/self/fdinfo", descriptor.name).useLines { lines ->
                lines.first { it.startsWith("flags:") }.substringAfter(':').trim().toLong(8)
            }
            assertTrue(flags and 0x80000L != 0L, "pathname descriptor survives exec")
        }
        RandomAccessData.open(file.path).use { assertContentEquals(payload, it.readAllBytes()) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            RandomAccessData.open(file.toPath()).use {
                assertContentEquals(payload, it.readAllBytes())
            }
        }
    }

    @Test
    fun regularAssetReadsOnlyItsRangeAndClosesAfterTheLastShare() {
        val file = temporary.newFile()
        file.writeBytes(byteArrayOf(91, 13, -1, 43, 69))
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val fd = descriptor.fileDescriptor
            val asset = AssetFileDescriptor(descriptor, 1, 3)
            RandomAccessData.open(asset, temporary.root, maxBytes = 0).use { rad ->
                rad.slice(1).share().use { shared ->
                    assertContentEquals(byteArrayOf(13, -1, 43), rad.readAllBytes())
                    rad.close()
                    assertTrue(fd.valid(), "a shared handle still owns the file")
                    assertContentEquals(byteArrayOf(-1, 43), shared.readAllBytes())
                }
                assertFalse(fd.valid(), "the last handle must close the original descriptor")
            }
        }
    }

    @Test
    fun pipeAssetsStopAtDeclaredLengthAndReportPrematureEof() {
        withPipe(byteArrayOf(13, -1, 43)) { descriptor ->
            RandomAccessData.open(AssetFileDescriptor(descriptor, 0, 2)).use {
                assertContentEquals(byteArrayOf(13, -1), it.readAllBytes())
            }
        }
        withPipe(byteArrayOf(13)) { descriptor ->
            val fd = descriptor.fileDescriptor
            assertFailsWith<EOFException> {
                RandomAccessData.open(AssetFileDescriptor(descriptor, 0, 2)).close()
            }
            assertFalse(fd.valid(), "early EOF still transfers descriptor ownership")
        }
    }

    @Test
    fun diskBudgetDistinguishesExactFitFromOverflowAndLeavesNoSpoolPath() {
        val directory = temporary.newFolder()
        val payload = byteArrayOf(13, -1, 43)
        withPipe(payload) { descriptor ->
            val fd = descriptor.fileDescriptor
            RandomAccessData.open(descriptor, directory, maxBytes = 3).use { rad ->
                assertFalse(fd.valid(), "copy completion closes the source pipe")
                assertContentEquals(payload, rad.readAllBytes())
                assertEquals(emptyList(), directory.list()?.toList(), "live spool has a name")
            }
        }
        withPipe(payload) { descriptor ->
            val fd = descriptor.fileDescriptor
            assertFailsWith<IOException> {
                RandomAccessData.open(descriptor, directory, maxBytes = 2).close()
            }
            assertFalse(fd.valid(), "overflow leaves the source pipe open")
            assertEquals(emptyList(), directory.list()?.toList(), "overflow leaves a spool file")
        }
    }

    @Test
    fun brokenReliablePipeReportsTheSenderErrorAtEof() {
        withPipe(byteArrayOf(13), error = "writer failed") { descriptor ->
            val fd = descriptor.fileDescriptor
            val failure = assertFailsWith<IOException> {
                RandomAccessData.open(descriptor).close()
            }
            assertTrue(failure.message.orEmpty().contains("writer failed"))
            assertFalse(fd.valid(), "reliable-pipe failure leaves the reader open")
        }
    }

    @Test
    fun interruptedCopyReleasesItsDescriptorAndUnlinkedSpool() {
        val directory = temporary.newFolder()
        withPipe(byteArrayOf(13)) { descriptor ->
            val fd = descriptor.fileDescriptor
            Thread.currentThread().interrupt()
            try {
                assertFailsWith<InterruptedIOException> {
                    RandomAccessData.open(descriptor, directory, maxBytes = 3).close()
                }
            } finally {
                Thread.interrupted()
            }
            assertFalse(fd.valid(), "interrupted copy leaves its reader open")
            assertEquals(
                emptyList(), directory.list()?.toList(), "interruption leaves a spool file",
            )
        }
    }

    @Test
    fun missingSpoolDirectoryStillClosesTheDescriptor() {
        withPipe(byteArrayOf(13)) { descriptor ->
            val fd = descriptor.fileDescriptor
            val missing = File(temporary.root, "missing")
            assertFailsWith<IOException> {
                RandomAccessData.open(descriptor, missing, maxBytes = 3).close()
            }
            assertFalse(fd.valid(), "a failed spool leaves the source pipe open")
        }
    }

    /** The descriptor is the file: its shared cursor and its deleted path must not matter. */
    @Test
    fun duplicateDescriptorReadsAnUnlinkedFileFromItsStart() {
        val payload = byteArrayOf(91, 13, -1, 43)
        val file = temporary.newFile().also { it.writeBytes(payload) }
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            .use { original ->
                Os.lseek(original.fileDescriptor, 3, OsConstants.SEEK_SET)
                original.dup()
            }
        val fd = descriptor.fileDescriptor
        assertTrue(file.delete())
        RandomAccessData.open(descriptor).use {
            assertContentEquals(payload, it.readAllBytes())
            assertContentEquals(byteArrayOf(-1, 43), it.slice(2).readAllBytes())
        }
        assertFalse(fd.valid(), "the last handle must close the duplicate")
    }

    /**
     * Real interrupts at random moments: old and new Android close the channel at different
     * points. The descriptor and every other handle must survive all of them.
     */
    @Test
    fun interruptedReaderLeavesTheFileReadable() {
        val payload = ByteArray(100_000) { (it * 31 + it / 251).toByte() }
        val readOnly = ParcelFileDescriptor.MODE_READ_ONLY
        for (open in listOf<(File) -> RandomAccessData>(
            { RandomAccessData.open(it) },
            { RandomAccessData.open(ParcelFileDescriptor.open(it, readOnly)) },
        )) {
            val file = temporary.newFile().also { it.writeBytes(payload) }
            open(file).use { rad ->
                assertTrue(file.delete())
                val stop = AtomicBoolean()
                val victim = thread {
                    val buffer = ByteArray(payload.size)
                    while (!stop.get()) {
                        try {
                            rad.read(buffer, 0)
                        } catch (_: IOException) {
                            Thread.interrupted()
                        }
                    }
                }
                try {
                    repeat(300) {
                        victim.interrupt()
                        assertContentEquals(payload, rad.readAllBytes())
                    }
                } finally {
                    stop.set(true)
                    victim.join()
                }
            }
        }
    }

    @Test
    fun writeOnlyDescriptorFailsReadsAndCloses() {
        val file = temporary.newFile().also { it.writeBytes(byteArrayOf(91, 13)) }
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY)
        val fd = descriptor.fileDescriptor
        assertFailsWith<IOException> {
            RandomAccessData.open(descriptor).use { it.readAllBytes() }
        }
        assertFalse(fd.valid(), "a failed read must not leak the descriptor")
    }

    @Test
    fun regularAssetLengthIsCheckedAgainstTheFile() {
        val file = temporary.newFile().also { it.writeBytes(byteArrayOf(91, 13, -1, 43)) }
        fun asset(offset: Long, length: Long) = AssetFileDescriptor(
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), offset, length,
        )
        // The platform itself allows an unknown length only from offset 0.
        RandomAccessData.open(asset(0, AssetFileDescriptor.UNKNOWN_LENGTH)).use {
            assertContentEquals(byteArrayOf(91, 13, -1, 43), it.readAllBytes())
        }
        val beyondTheFile = listOf(0L to 5L, 1L to 4L, 0L to Int.MAX_VALUE.toLong(), 5L to 1L)
        for ((offset, length) in beyondTheFile) {
            val asset = asset(offset, length)
            val fd = asset.parcelFileDescriptor.fileDescriptor
            assertFailsWith<IOException> { RandomAccessData.open(asset).close() }
            assertFalse(fd.valid(), "offset=$offset length=$length leaves the asset open")
        }
    }

    @Test
    fun pathnameOpenRejectsAFifo() {
        val fifo = File(temporary.root, "fifo")
        Os.mkfifo(fifo.path, 0x180) // 0600
        // A bad implementation must fail an assertion, even if it opens without O_NONBLOCK.
        val holder = Os.open(fifo.path, OsConstants.O_RDWR, 0)
        try {
            assertFailsWith<IOException> { RandomAccessData.open(fifo).close() }
            assertFailsWith<IOException> { RandomAccessData.open(fifo.path).close() }
        } finally {
            Os.close(holder)
        }
    }

    private inline fun withPipe(
        payload: ByteArray,
        error: String? = null,
        read: (ParcelFileDescriptor) -> Unit,
    ) {
        val (reader, writer) = ParcelFileDescriptor.createReliablePipe()
        reader.use {
            writer.use {
                // Fixtures fit in the pipe before a reader starts, so no worker or sleep is needed.
                val written = Os.write(writer.fileDescriptor, payload, 0, payload.size)
                assertEquals(payload.size, written)
                if (error == null) writer.close() else writer.closeWithError(error)
            }
            read(reader)
        }
    }
}
