package fluxo.io.rad

import fluxo.io.internal.AccessorRad
import fluxo.io.internal.SharedDataAccessor
import fluxo.io.util.EMPTY_AUTO_CLOSEABLE_ARRAY
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
/** What each [asAsync] overload does with a read whose caller is cancelled, on every target. */
internal class AsAsyncCancellationTest {

    /** Holds what it is given until [runQueued], as a busy worker pool would. */
    private class BusyDispatcher : CoroutineDispatcher() {
        private val queued = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queued += block
        }

        fun runQueued() {
            while (true) (queued.removeFirstOrNull() ?: return).run()
        }
    }

    private class CountingAccess(private val duringRead: () -> Unit = {}) :
        SharedDataAccessor(EMPTY_AUTO_CLOSEABLE_ARRAY) {
        var reads = 0
        override val size: Long get() = DATA.size.toLong()

        override fun read(bytes: ByteArray, position: Long, offset: Int, length: Int): Int {
            reads++
            duringRead()
            DATA.copyInto(bytes, offset, position.toInt(), position.toInt() + length)
            return length
        }

        override fun releaseApi() = Unit
    }

    /** RED if the read starts although nobody waits for its result any more. */
    @Test
    fun offloadedReadThatIsStillQueuedNeverStartsOnceCancelled() = runTest(timeout = 9.seconds) {
        val access = CountingAccess()
        val worker = BusyDispatcher()
        AccessorRad(access).asAsync { read -> withContext(worker) { read() } }.use { rad ->
            val out = ByteArray(DATA.size)
            val caller = launch(start = CoroutineStart.UNDISPATCHED) { rad.readFully(out) }
            caller.cancel()
            worker.runQueued()
            caller.join()
            assertTrue(caller.isCancelled)
            assertEquals(0, access.reads)
            assertContentEquals(ByteArray(DATA.size), out)

            // The same adapter still reads for the next caller.
            val next = launch(start = CoroutineStart.UNDISPATCHED) { rad.readFully(out) }
            worker.runQueued()
            next.join()
            assertContentEquals(DATA, out)
        }
    }

    /** The dispatcher overload cannot see the cancellation: its documented limit. */
    @Test
    fun dispatcherOverloadStillRunsACancelledQueuedRead() = runTest(timeout = 9.seconds) {
        val access = CountingAccess()
        val worker = BusyDispatcher()
        AccessorRad(access).asAsync(worker).use { rad ->
            val out = ByteArray(DATA.size)
            val caller = launch(start = CoroutineStart.UNDISPATCHED) { rad.readFully(out) }
            caller.cancel()
            testScheduler.runCurrent()
            assertFalse(caller.isCompleted, "Released a destination the queued read will fill")
            worker.runQueued()
            caller.join()
            assertEquals(1, access.reads)
            assertContentEquals(DATA, out)
        }
    }

    /** RED if a cancellation during the read hands the destination back before the read ends. */
    @Test
    fun offloadedReadKeepsTheDestinationWhenCancelledMidway() = runTest(timeout = 9.seconds) {
        var cancelCaller = {}
        val access = CountingAccess { cancelCaller() }
        val worker = BusyDispatcher()
        AccessorRad(access).asAsync { read -> withContext(worker) { read() } }.use { rad ->
            val out = ByteArray(DATA.size)
            var releasedWith: ByteArray? = null
            val caller = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    rad.readFully(out)
                } finally {
                    releasedWith = out.copyOf()
                }
            }
            cancelCaller = {
                caller.cancel()
                testScheduler.runCurrent()
            }
            worker.runQueued()
            caller.join()
            assertTrue(caller.isCancelled)
            assertContentEquals(DATA, releasedWith)
        }
    }

    private companion object {
        private val DATA = ByteArray(16) { (it + 1).toByte() }
    }
}
