package fluxo.io.rad

import fluxo.io.IOException
import fluxo.io.nio.positionCompat
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.channels.WritableByteChannel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** An interrupted reader fails alone: everyone else keeps reading the same file. */
internal class RadInterruptedReaderTest {

    @Rule
    @JvmField
    val temporary = TemporaryFolder()

    /** Longer than the JDK's transfer chunk, so a transfer reads again after its first write. */
    private val bytes = ByteArray(100_000) { (it * 31 + it / 251).toByte() }

    private val descriptorOwners = ArrayList<FileInputStream>()

    private val openers = mapOf<String, (File) -> RandomAccessData>(
        "open(File)" to { RandomAccessData.open(it) },
        "open(Path)" to { RandomAccessData.open(it.toPath()) },
        "forFileChannel(File)" to { RadFileChannelAccessor(it) },
        "forFileChannel(FileDescriptor)" to {
            // Kept, because Java 8 closes the descriptor when it collects its first stream.
            RadFileChannelAccessor(FileInputStream(it).also(descriptorOwners::add).fd)
        },
    )

    private fun newFile(): File = temporary.newFile().also { it.writeBytes(bytes) }

    /**
     * Interrupts this thread between two reads of one JDK transfer, so the JDK itself closes the
     * channel at a known point, without timing.
     */
    private fun interruptInsideATransfer(rad: RandomAccessData) {
        val target = object : WritableByteChannel {
            override fun isOpen() = true
            override fun close() = Unit
            override fun write(src: ByteBuffer): Int {
                Thread.currentThread().interrupt()
                return src.remaining().also { src.positionCompat(src.limit()) }
            }
        }
        try {
            assertFailsWith<ClosedByInterruptException> { rad.transferTo(target) }
        } finally {
            assertTrue(Thread.interrupted(), "the interrupt must stay visible to the caller")
        }
    }

    @Test
    fun otherHandlesKeepReadingTheSameFile() {
        for ((name, open) in openers) {
            val file = newFile()
            open(file).use { rad ->
                rad.share().use { interrupted -> interruptInsideATransfer(interrupted) }
                // Same path, other content: a reopen by path would read these zeros.
                if (file.delete()) file.writeBytes(ByteArray(bytes.size))
                assertContentEquals(bytes, rad.readAllBytes(), name)
                assertEquals(bytes[7].toInt() and 0xFF, rad.readByteAt(7), name)
                interruptInsideATransfer(rad)
                assertContentEquals(bytes, rad.readAllBytes(), "$name, second interrupt")
            }
        }
    }

    /** Real interrupts at random moments, while other threads read through one shared file. */
    @Test
    fun concurrentReadersSurviveRepeatedInterrupts() {
        RandomAccessData.open(newFile()).use { rad ->
            val stop = AtomicBoolean()
            val failure = AtomicReference<Throwable>()
            val readers = List(3) { index ->
                thread {
                    try {
                        var position = index * 1000
                        while (!stop.get()) {
                            position = (position + 7919) % (bytes.size - 4096)
                            val expected = bytes.copyOfRange(position, position + 4096)
                            assertContentEquals(expected, rad.readFrom(position.toLong(), 4096))
                        }
                    } catch (e: Throwable) {
                        failure.compareAndSet(null, e)
                    }
                }
            }
            val victim = thread {
                val buffer = ByteArray(4096)
                while (!stop.get()) {
                    try {
                        rad.read(buffer, 0)
                    } catch (_: IOException) {
                        Thread.interrupted()
                    }
                }
            }
            repeat(2000) {
                victim.interrupt()
                Thread.yield()
            }
            stop.set(true)
            (readers + victim).forEach { it.join() }
            assertNull(failure.get(), "a reader nobody interrupted failed: ${failure.get()}")
        }
    }

    @Test
    fun aPassedChannelSurvivesAReadOnAnInterruptedThread() {
        FileChannel.open(newFile().toPath()).use { channel ->
            RadFileChannelAccessor(channel).use { rad ->
                Thread.currentThread().interrupt()
                try {
                    assertFailsWith<ClosedByInterruptException> { rad.read(ByteArray(4), 0) }
                } finally {
                    assertTrue(Thread.interrupted())
                }
                assertContentEquals(bytes, rad.readAllBytes())
                interruptInsideATransfer(rad)
                assertFailsWith<IOException> { rad.readAllBytes() }
            }
        }
    }
}
