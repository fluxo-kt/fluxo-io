package fluxo.io.rad

import fluxo.io.IOException
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * The [asAsync] adapter's own promises; its read results are covered on every implementation
 * by [AbstractRandomAccessDataTest].
 */
internal class RadAsAsyncTest {

    private companion object {
        private val DATA = ByteArray(16) { it.toByte() }
        private const val IO_THREAD = "rad-blocking-io"
    }

    /** RED if a context without a dispatcher is accepted: reads would block the caller. */
    @Test
    fun contextWithoutDispatcherIsRejected() {
        val e = assertFailsWith<IllegalArgumentException> {
            RadByteArrayAccessor(DATA).asAsync(EmptyCoroutineContext)
        }
        assertContains(e.message.orEmpty(), "Dispatchers.IO")
    }

    /**
     * RED if the blocking read runs on the caller's thread instead of the given dispatcher, or if
     * the caller resumes on the IO thread (its own code would then run there).
     */
    @Test
    fun blockingReadRunsOnTheGivenDispatcherAndTheCallerResumesOnItsOwn() {
        val readThread = AtomicReference<String>()
        val rad = StreamFactoryRadAccessor(DATA.size.toLong()) {
            object : InputStream() {
                private val src = ByteArrayInputStream(DATA)
                override fun read(): Int = src.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    readThread.set(Thread.currentThread().name)
                    return src.read(b, off, len)
                }
            }
        }
        val executor = Executors.newSingleThreadExecutor { Thread(it, IO_THREAD) }
        try {
            val async = rad.asAsync(executor.asCoroutineDispatcher())
            val out = ByteArray(4)
            runBlocking {
                val caller = Thread.currentThread()
                assertEquals(4, async.readFully(out, position = 3))
                assertEquals(caller, Thread.currentThread())
            }
            assertEquals(DATA.copyOfRange(3, 7).toList(), out.toList())
            assertEquals(IO_THREAD, readThread.get())
            async.close()
        } finally {
            executor.shutdown()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellationKeepsTheDestinationUntilTheReadSettles() = runTest(timeout = 9.seconds) {
        val entered = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val rad = StreamFactoryRadAccessor(DATA.size.toLong()) {
            object : ByteArrayInputStream(DATA) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    entered.complete(Unit)
                    finish.await()
                    return super.read(b, off, len)
                }
            }
        }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            rad.asAsync(worker).use { async ->
                val destination = ByteArray(DATA.size)
                val read = launch { async.readFully(destination) }
                try {
                    entered.await()
                    read.cancel()
                    // Drain any cancellation resumption while the worker still owns the array.
                    runCurrent()
                    assertFalse(read.isCompleted, "Cancellation released a destination in use")
                } finally {
                    finish.countDown()
                }
                read.join()
                assertContentEquals(DATA, destination)
            }
        }
    }

    /**
     * The adapter takes over the handle it wraps (RED if closing it leaks the source), and a
     * `share()` keeps the original usable.
     */
    @Test
    fun adapterOwnsTheHandleItWraps() {
        val owned = RadByteArrayAccessor(DATA)
        owned.asAsync(Dispatchers.IO).close()
        assertFailsWith<IOException> { owned.readByteAt(0) }

        val kept = RadByteArrayAccessor(DATA)
        kept.share().asAsync(Dispatchers.IO).close()
        assertEquals(1, kept.readByteAt(1))
        kept.close()
    }

    /** Slices read relative to their start; a share outlives the adapter it came from. */
    @Test
    fun adapterSlicesAndSharesFollowTheWrappedHandle() = runBlocking {
        // An in-memory read can settle inline before the caller's continuation suspends.
        val async = RadByteArrayAccessor(DATA).asAsync(Dispatchers.Unconfined)
        val out = ByteArray(3)
        assertEquals(3, async.slice(5, 8).readFully(out, position = 2))
        assertEquals(listOf<Byte>(7, 8, 9), out.toList())
        val shared = async.share()
        async.close()
        assertEquals(2, shared.read(out, position = 14))
        assertFailsWith<IOException> { async.read(out) }
        shared.close()
    }
}
