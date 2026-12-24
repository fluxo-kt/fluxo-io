@file:Suppress("KotlinConstantConditions", "KDocUnresolvedReference", "LargeClass", "LongMethod")

package fluxo.io.rad

import fluxo.io.IOException
import fluxo.io.nio.clearCompat
import fluxo.io.nio.flipCompat
import fluxo.io.nio.releaseCompat
import fluxo.io.toArray
import fluxo.io.util.EMPTY_BYTE_ARRAY
import fluxo.io.util.toIntChecked
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.ClosedChannelException
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The JVM behaviour every source must share: [RadContract] over a real file, plus the JVM-only read
 * paths. Subclasses supply the factories. A file that changes while open is [RadChangingFileTest].
 */
@Suppress("AbstractClassCanBeConcreteClass") // JUnit runs only concrete fixtures with a factory.
internal abstract class AbstractRandomAccessDataTest(
    @JvmField
    protected val factory: (File) -> RandomAccessData,
) {

    companion object {
        private val DEFAULT_TIMEOUT = 9.seconds

        val BYTES = ByteArray(256)

        init {
            for (i in BYTES.indices) {
                BYTES[i] = i.toByte()
            }
        }


        const val LONG_GIVES_INT_MINUS_2: Long = Int.MAX_VALUE.toLong() + Int.MAX_VALUE
        const val LONG_GIVES_INT_0: Long = LONG_GIVES_INT_MINUS_2 + 2
        const val LONG_GIVES_INT_2: Long = LONG_GIVES_INT_MINUS_2 + 4
        const val LONG_NEG_GIVES_INT_2: Long = -LONG_GIVES_INT_MINUS_2
    }

    protected lateinit var tempFile: File
    protected lateinit var rad: RandomAccessData
    private val extraFiles = ArrayList<File>()

    /** Opens [bytes] through [factory] over a temp file deleted after the test. */
    protected fun openFile(bytes: ByteArray): RandomAccessData {
        val file = File.createTempFile("rad", "tmp").also(extraFiles::add)
        file.writeBytes(bytes)
        return factory(file)
    }


    @BeforeTest
    fun setup() {
        tempFile = File.createTempFile("tempFile", "tmp")
        tempFile.writeBytes(BYTES)
        rad = factory(tempFile)
    }

    @AfterTest
    fun cleanup() {
        try {
            rad.close()
        } finally {
            tempFile.delete()
            extraFiles.forEach(File::delete)
        }
    }


    /** The cross-platform contract, run against this implementation over a real temp file. */
    @Test
    fun contract() = RadContract.verify(::openFile)

    /**
     * After its handle closes, every JVM-only read path of the handle and of its slices fails
     * with [IOException] (the common paths are in [RadContract]). Each path is listed because
     * an implementation may route it through its own fast-path override.
     *
     * Sequentially this rejects at the handle, before any resource is touched. Memory safety
     * when a close races an in-flight read rests on the resource lease, which
     * [RadConcurrentCloseTest] exercises.
     */
    @Test
    fun readingClosedHolderThrowsNotCrashes() = runTest(timeout = DEFAULT_TIMEOUT) {
        val view = rad.slice(1)
        rad.close()

        val sink = Channels.newChannel(ByteArrayOutputStream())
        for (closed in arrayOf(rad, view)) {
            assertFailsWith<IOException> { closed.readByteAt(0) }
            assertFailsWith<IOException> { closed.read(ByteBuffer.allocate(1), 0) }
            assertFailsWith<IOException> { closed.transferTo(sink) }
            assertFailsWith<IOException> { closed.transferTo(ByteArrayOutputStream()) }
            assertFailsWith<IOException> { closed.asInputStream() }
        }
    }

    @Test
    fun testConcurrency() {
        val readerCount = 4
        val start = CyclicBarrier(readerCount)
        val reads = List(readerCount) { path ->
            Callable {
                val sliceStart = path * 3 + 1
                val slice = rad.slice(sliceStart.toLong())
                val destination = ByteArray(9)
                val buffer = ByteBuffer.wrap(destination)
                start.await()
                // Distinct slices and positions expose a shared cursor as wrong bytes.
                repeat(96) { step ->
                    val position = ((step * 13 + path * 17) % 128).toLong()
                    val absolute = sliceStart + position.toInt()
                    if (path == 3) {
                        assertEquals(BYTES[absolute].toInt() and 0xFF, slice.readByteAt(position))
                    } else {
                        val count = when (path) {
                            0 -> slice.read(destination, position)
                            1 -> slice.readFully(destination, position)
                            else -> {
                                buffer.clearCompat()
                                slice.read(buffer, position)
                            }
                        }
                        assertTrue(count in 1..destination.size)
                        for (i in 0 until count) {
                            assertEquals(BYTES[absolute + i], destination[i])
                        }
                    }
                }
            }
        }
        val workers = Executors.newFixedThreadPool(readerCount)
        try {
            workers.invokeAll(reads, 5, TimeUnit.SECONDS).forEach { it.get() }
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun testReadByte() = runTest(timeout = DEFAULT_TIMEOUT) {
        val copy = rad.slice(0, rad.size)
        arrayOf(rad, copy, rad.slice(0, 8)).forEachIndexed { ri, rad ->
            val d = "rad #$ri"
            val size = rad.size
            for (i in 0 until size.toIntChecked()) {
                assertEquals(BYTES[i].toInt() and 0xFF, rad.readByteAt(i.toLong()), "$d, index #$i")
            }

            assertEquals(-1, rad.readByteAt(size), d)
            assertEquals(-1, rad.readByteAt(size + 1), d)
            assertEquals(-1, rad.readByteAt(size + 100), d)
            assertEquals(-1, rad.readByteAt(Int.MAX_VALUE.toLong()), d)
            assertEquals(-1, rad.readByteAt(Long.MAX_VALUE), d)
            assertEquals(-1, rad.readByteAt(LONG_GIVES_INT_MINUS_2), d)
            assertEquals(-1, rad.readByteAt(LONG_GIVES_INT_0), d)
            assertEquals(-1, rad.readByteAt(LONG_GIVES_INT_2), d)

            assertIOB(d) { rad.readByteAt(-1) }
            assertIOB(d) { rad.readByteAt(Int.MIN_VALUE.toLong()) }
            assertIOB(d) { rad.readByteAt(Long.MIN_VALUE) }
            assertIOB(d) { rad.readByteAt(LONG_NEG_GIVES_INT_2) }
        }
    }

    @Test
    fun testReadBuffer() = runTest(timeout = DEFAULT_TIMEOUT) {
        openFile(RadContract.bytes()).use { data ->
            RadContract.verifyPositionalRead(data) { array, p -> read(ByteBuffer.wrap(array), p) }
        }

        // The same bytes 2..4 from position 2, and through a slice whose section starts at 1.
        for ((source, position) in listOf(rad to 2L, rad.slice(1, 9) to 1L)) for (buffer in arrayOf(
            ByteBuffer.wrap(ByteArray(3)),
            // A heap slice: its view starts at arrayOffset 5 of the backing array.
            ByteBuffer.wrap(ByteArray(8), 5, 3).slice(),
            ByteBuffer.allocateDirect(3),
        )) {
            try {
                val read = source.read(buffer, position)
                assertEquals(3, read)
                assertEquals(3, buffer.capacity())
                assertEquals(3, buffer.position())
                assertEquals(3, buffer.limit())
                assertEquals(EMPTY_BYTE_ARRAY, buffer.toArray())
                buffer.flipCompat()
                assertEquals(byteArrayOf(2, 3, 4), buffer.toArray(), "$position $buffer")
            } finally {
                buffer.releaseCompat()
            }
        }
    }

    /**
     * Every transfer path, on a slice that starts past 0 (impls add their section offset) and
     * spans several copy buffers (the minimum buffer is 1 KiB), with the returned count.
     */
    @Test
    fun testTransferTo() {
        val data = ByteArray(5000) { (it * 31 + 7).toByte() }
        val file = File.createTempFile("transferTo", "tmp")
        try {
            file.writeBytes(data)
            factory(file).use { whole ->
                val expected = data.copyOfRange(3, data.size - 2)
                val slice = whole.slice(3, expected.size.toLong())
                val transfers = mapOf<String, RandomAccessData.(ByteArrayOutputStream) -> Long>(
                    "stream" to { transferTo(it, 1024) },
                    "channel" to { transferTo(Channels.newChannel(it)) },
                    "channel, heap buffer" to { transferTo(Channels.newChannel(it), 1024, false) },
                    "channel, direct buffer" to { transferTo(Channels.newChannel(it), 1024, true) },
                )
                val sources = listOf(slice to expected, whole.slice(0, 0) to EMPTY_BYTE_ARRAY)
                val cases = transfers.entries.flatMap { t -> sources.map { t to it } }
                for ((transfer, source) in cases) {
                    val (name, copy) = transfer
                    val (src, bytes) = source
                    val out = ByteArrayOutputStream()
                    assertEquals(bytes.size.toLong(), src.copy(out), name)
                    assertEquals(bytes, out.toByteArray(), name)
                }
            }
        } finally {
            file.delete()
        }
    }

    /**
     * Into a real file, where the JDK may copy inside the kernel. The bytes must land at the
     * target position and move it on, with buffers smaller and larger than the data.
     */
    @Test
    fun transferContinuesARealFileAtItsPosition() {
        val data = ByteArray(5000) { (it * 31 + 7).toByte() }
        val prefix = byteArrayOf(91, 13, -1)
        val source = openFile(data)
        val target = File.createTempFile("transferTarget", "tmp").also(extraFiles::add)
        val part = source.slice(3, 4000)
        val expected = prefix + data.copyOfRange(3, 4003)
        val transfers = mutableMapOf<String, (FileOutputStream) -> Long>(
            "channel" to { part.transferTo(it.channel) },
        )
        for (bufferSize in intArrayOf(1024, 4096, 262_144)) {
            transfers["stream, $bufferSize"] = { part.transferTo(it, bufferSize) }
            for (direct in booleanArrayOf(true, false)) {
                transfers["channel, $bufferSize, direct=$direct"] =
                    { part.transferTo(it.channel, bufferSize, direct) }
            }
        }
        source.use {
            for ((name, transfer) in transfers) {
                FileOutputStream(target).use { out ->
                    out.write(prefix)
                    assertEquals(4000L, transfer(out), name)
                    assertEquals(4003L, out.channel.position(), name)
                }
                assertEquals(expected, target.readBytes(), name)
            }
        }
    }

    /** [asAsync] over every source, by the same table as its blocking reads. */
    @Test
    fun asyncReadsFollowTheContract() = openFile(RadContract.bytes()).use { data ->
        RadContract.verifyPositionalRead(data) { array, position ->
            runBlocking { share().asAsync(Dispatchers.IO).use { it.read(array, position) } }
        }
        RadContract.verifyPositionalRead(data) { array, position ->
            runBlocking { share().asAsync(Dispatchers.IO).use { it.readFully(array, position) } }
        }
    }

    /** A failing target is the caller's problem: its own exception, not a source-closed one. */
    @Test
    fun transferToClosedTargetThrowsTheTargetsError() {
        val target = Channels.newChannel(ByteArrayOutputStream()).apply { close() }
        assertFailsWith<ClosedChannelException> { rad.transferTo(target) }
        assertEquals(BYTES[1].toInt(), rad.readByteAt(1))
    }

    /** Slicing does no I/O: an interrupted thread may slice without closing interruptible data. */
    @Test
    fun sliceOnInterruptedThreadKeepsDataReadable() {
        Thread.currentThread().interrupt()
        try {
            rad.slice(1, 2).share().close()
        } finally {
            Thread.interrupted()
        }
        assertEquals(BYTES[1].toInt(), rad.readByteAt(1))
    }


    protected fun assertIOB(description: String? = null, throwingCallable: () -> Unit) {
        assertFailsWith<IndexOutOfBoundsException>(description, throwingCallable)
    }

    protected fun assertEquals(expected: ByteArray, actual: ByteArray, message: String? = null) {
        assertEquals(expected.asList(), actual.asList(), message)
    }
}
