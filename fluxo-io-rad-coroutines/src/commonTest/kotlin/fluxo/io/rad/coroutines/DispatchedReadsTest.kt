package fluxo.io.rad.coroutines

import fluxo.io.IOException
import fluxo.io.internal.radOf
import fluxo.io.rad.AsyncRandomAccessData
import fluxo.io.rad.RadByteArrayAccessor
import fluxo.io.rad.RandomAccessData
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
internal class DispatchedReadsTest {

    /** Holds what it is given until [runQueued], as a busy thread pool would. */
    private class BusyDispatcher : CoroutineDispatcher() {
        private val queued = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queued += block
        }

        fun runQueued() {
            while (true) (queued.removeFirstOrNull() ?: return).run()
        }
    }

    private class Source(duringRead: () -> Unit = {}) {
        var reads = 0
        var closes = 0
        val rad: RandomAccessData = radOf(DATA.size.toLong(), { closes++ }) { to, at, offset, n ->
            reads++
            duringRead()
            DATA.copyInto(to, offset, at.toInt(), at.toInt() + n)
            n
        }
    }

    /** RED if the read starts although nobody waits for its result any more. */
    @Test
    fun aQueuedReadNeverStartsOnceCancelled() = runTest(timeout = 9.seconds) {
        val source = Source()
        val pool = BusyDispatcher()
        source.rad.asAsync(pool).use { data ->
            val out = ByteArray(DATA.size)
            val reader = launch(start = CoroutineStart.UNDISPATCHED) { data.readFully(out) }
            reader.cancel()
            pool.runQueued()
            reader.join()
            assertTrue(reader.isCancelled)
            assertEquals(0, source.reads)

            // One reader's cancellation costs the others nothing.
            val next = launch(start = CoroutineStart.UNDISPATCHED) { data.readFully(out) }
            pool.runQueued()
            next.join()
            assertContentEquals(DATA, out)
        }
    }

    /** RED if the caller gets its buffer back while the read still writes to it. */
    @Test
    fun aRunningReadIsWaitedForWhenCancelled() = runTest(timeout = 9.seconds) {
        var cancelReader = {}
        val source = Source { cancelReader() }
        val pool = BusyDispatcher()
        source.rad.asAsync(pool).use { data ->
            val out = ByteArray(DATA.size)
            var returned: ByteArray? = null
            val reader = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    data.readFully(out)
                } finally {
                    returned = out.copyOf()
                }
            }
            cancelReader = {
                reader.cancel()
                testScheduler.runCurrent()
            }
            pool.runQueued()
            reader.join()
            assertTrue(reader.isCancelled)
            assertContentEquals(DATA, returned)
        }
    }

    /** RED if the opened file leaks: the cancelled caller never receives a handle to close. */
    @Test
    fun aCallerCancelledDuringTheOpenLeavesNothingOpen() = runTest(timeout = 9.seconds) {
        val source = Source()
        val pool = BusyDispatcher()
        var cancelCaller = {}
        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            openOn(pool) { source.rad.also { cancelCaller() } }
        }
        cancelCaller = { caller.cancel() }
        pool.runQueued()
        caller.join()
        assertTrue(caller.isCancelled)
        assertEquals(1, source.closes)
    }

    @Test
    fun aMissingFileFailsAtOpen() = runTest(timeout = 9.seconds) {
        assertFailsWith<IOException> { AsyncRandomAccessData.open("/missing/fluxo-io/file") }
    }

    /** RED if closing the result leaks the source, or a share dies with the original. */
    @Test
    fun lifetimeFollowsTheWrappedHandle() = runTest(timeout = 9.seconds) {
        val source = Source()
        val data = source.rad.asAsync()
        val shared = data.share()
        val slice = data.slice(5, 8)
        val out = ByteArray(3)
        assertEquals(3, slice.readFully(out, position = 2))
        assertContentEquals(DATA.copyOfRange(7, 10), out)

        data.close()
        assertFailsWith<IOException> { data.read(out) }
        assertFailsWith<IOException> { slice.read(out) }
        assertEquals(0, source.closes)
        assertEquals(2, shared.read(out, position = 14))
        shared.close()
        assertEquals(1, source.closes)
    }

    @Test
    fun readingPastTheEndReturnsMinusOne() = runTest(timeout = 9.seconds) {
        RadByteArrayAccessor(ByteArray(0)).asAsync().use { empty ->
            assertEquals(-1, empty.read(ByteArray(1)))
            assertEquals(-1, empty.readFully(ByteArray(1)))
        }
    }

    private companion object {
        private val DATA = ByteArray(16) { (it + 1).toByte() }
    }
}
