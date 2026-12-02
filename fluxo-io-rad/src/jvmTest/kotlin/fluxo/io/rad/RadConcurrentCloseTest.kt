package fluxo.io.rad

import fluxo.io.IOException
import fluxo.io.nio.positionCompat
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.WritableByteChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Deterministic reproducers for the *concurrent* close-during-read hazards (the sequential case
 * is covered by [AbstractRandomAccessDataTest.readingClosedHolderThrowsNotCrashes]). Each drives a
 * real read past its lease, freeze it mid-flight on a latch, run a full [close] from another
 * thread, then resume — exercising the exact window the guards protect. No mocks: a real
 * [InputStream]/[WritableByteChannel] whose blocking point is latch-coordinated.
 */
internal class RadConcurrentCloseTest {

    private companion object {
        private val DATA = ByteArray(64) { it.toByte() }
        // < DATA.size, so the read leaves data and the stream is re-pooled (not closed at EOF)
        private const val PARTIAL = 32
        private const val TIMEOUT_S = 5L
    }

    private fun closeDuringRead(
        rad: RandomAccessData,
        entered: CountDownLatch,
        proceed: CountDownLatch,
        whileParked: () -> Unit = {},
        read: () -> Unit,
    ) {
        val workers = Executors.newFixedThreadPool(2) { task ->
            // A broken backend must fail the test without keeping the test JVM alive.
            Thread(task, "rad-close-test").apply { isDaemon = true }
        }
        try {
            val reader = workers.submit { read() }
            try {
                assertTrue(entered.await(TIMEOUT_S, TimeUnit.SECONDS), "read never entered")
                // Await real close completion while the read is still parked.
                workers.submit { rad.close() }.get(TIMEOUT_S, TimeUnit.SECONDS)
                whileParked()
            } finally {
                proceed.countDown()
            }
            reader.get(TIMEOUT_S, TimeUnit.SECONDS)
        } finally {
            workers.shutdownNow()
        }
    }

    /**
     * A stream re-pooled by a read that was in flight while the resource closed must NOT leak:
     * the pool is drained exactly once, so a put after the drain would never be closed. The read's
     * lease defers the drain until the read ends, so the re-pooled stream is drained too.
     * Without that, `opened > closed` (RED).
     */
    @Test
    fun streamRePooledDuringConcurrentCloseIsNotLeaked() {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val readEntered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val rad = StreamFactoryRadAccessor(DATA.size.toLong()) {
            opened.incrementAndGet()
            object : InputStream() {
                private val src = ByteArrayInputStream(DATA)
                override fun read(): Int = src.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    readEntered.countDown()
                    proceed.await()
                    return src.read(b, off, len)
                }
                override fun close() {
                    closed.incrementAndGet()
                    src.close()
                }
            }
        }

        closeDuringRead(rad, readEntered, proceed) {
            assertContentEquals(DATA.copyOf(PARTIAL), rad.readFrom(0, PARTIAL))
        }
        assertTrue(opened.get() >= 1, "no stream was opened")
        assertEquals(opened.get(), closed.get(), "a re-pooled stream leaked after concurrent close")
    }

    /**
     * Concurrent `close` while a read is mid-`factory()` must (a) NOT wait for it: a slow or
     * hostile user factory cannot DoS close; (b) let that read, which started before the close,
     * complete normally; (c) still close the stream it opened once it ends, never leaking it
     * past the pool drain. RED if close waits for the factory, or if
     * the opened stream outlives the release (`opened != closed`).
     */
    @Test
    fun concurrentCloseDoesNotBlockOnFactoryAndOrphanStreamIsClosed() {
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        val factoryEntered = CountDownLatch(1)
        val proceedFactory = CountDownLatch(1)
        val rad = StreamFactoryRadAccessor(DATA.size.toLong()) {
            factoryEntered.countDown()
            proceedFactory.await()
            opened.incrementAndGet()
            object : InputStream() {
                private val src = ByteArrayInputStream(DATA)
                override fun read(): Int = src.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, len)
                override fun close() {
                    closed.incrementAndGet()
                    src.close()
                }
            }
        }

        closeDuringRead(rad, factoryEntered, proceedFactory) {
            assertContentEquals(DATA.copyOf(PARTIAL), rad.readFrom(0, PARTIAL))
        }

        assertEquals(1, opened.get(), "factory ran exactly once")
        assertEquals(1, closed.get(), "orphan stream was leaked after concurrent close")
        assertFailsWith<IOException> { rad.readFrom(0, PARTIAL) }
    }

    /**
     * The mmap/direct unmap must not run while a read is in flight, else it frees the buffer
     * under an in-flight `get` (native use-after-free). Proven on a heap buffer (no crash risk)
     * whose release is observed through a resource closed with it: `close` returns at once,
     * but the release waits for the in-flight `transferTo` to end. Without the read's lease
     * the resource closes mid-read (RED), caught before it can ever crash on a real mmap.
     */
    @Test
    fun unmapWaitsForInFlightRead() {
        val writeEntered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val released = AtomicInteger()
        val resource = AutoCloseable { released.incrementAndGet() }
        val rad = RadByteBufferAccessor(ByteBuffer.wrap(DATA), resources = arrayOf(resource))

        val channel = object : WritableByteChannel {
            override fun write(src: ByteBuffer): Int {
                writeEntered.countDown()
                proceed.await()
                val n = src.remaining()
                src.positionCompat(src.limit())
                return n
            }
            override fun isOpen() = true
            override fun close() = Unit
        }

        closeDuringRead(rad, writeEntered, proceed, whileParked = {
            assertEquals(0, released.get(), "resource released mid-read: release not deferred")
        }) {
            assertEquals(DATA.size.toLong(), rad.transferTo(channel))
        }

        assertEquals(1, released.get(), "release must run exactly once, when the read ends")
        assertFailsWith<IOException> { rad.readByteAt(0) }
    }
}
