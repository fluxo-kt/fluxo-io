@file:OptIn(
    ExperimentalCoroutinesApi::class,
    DelicateCoroutinesApi::class,
    ObsoleteWorkersApi::class,
)

package fluxo.io.rad

import fluxo.io.internal.AccessorRad
import fluxo.io.internal.SharedDataAccessor
import fluxo.io.util.EMPTY_AUTO_CLOSEABLE_ARRAY
import kotlin.concurrent.AtomicInt
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** [asAsync] with real worker threads: the library itself brings no coroutines to Native. */
internal class NativeAsAsyncTest {

    /** Counts its reads and holds each one until [open]. */
    private class GatedAccess(private val bytes: ByteArray) :
        SharedDataAccessor(EMPTY_AUTO_CLOSEABLE_ARRAY) {
        val open = AtomicInt(1)
        val reads = AtomicInt(0)
        val readThread = AtomicInt(-1)
        override val size: Long get() = bytes.size.toLong()

        override fun read(bytes: ByteArray, position: Long, offset: Int, length: Int): Int {
            readThread.value = Worker.current.id
            reads.incrementAndGet()
            while (open.value == 0) Unit
            this.bytes.copyInto(bytes, offset, position.toInt(), position.toInt() + length)
            return length
        }

        override fun releaseApi() = Unit
    }

    private val data = ByteArray(4096) { (it * 31).toByte() }

    @Test
    fun parallelReadsOnWorkersReturnTheRightBytes() = runBlocking<Unit> {
        withTimeout(9.seconds) {
            RadByteArrayAccessor(data).asAsync(Dispatchers.IO).use { rad ->
                List(500) { i ->
                    async(Dispatchers.Default) {
                        rad.share().use { own ->
                            val out = ByteArray(64)
                            assertEquals(64, own.slice(i.toLong()).readFully(out, position = 7))
                            assertContentEquals(data.copyOfRange(i + 7, i + 71), out)
                        }
                    }
                }.awaitAll()
            }
        }
    }

    /** RED if the read blocks the caller's thread, or cancellation returns a buffer in use. */
    @Test
    fun aReadRunsOnTheWorkerAndKeepsTheDestinationWhenCancelled() = runBlocking<Unit> {
        val access = GatedAccess(data).apply { open.value = 0 }
        newSingleThreadContext("rad-blocking-io").use { worker ->
            AccessorRad(access).asAsync(worker).use { rad ->
                val caller = Worker.current.id
                val out = ByteArray(16)
                val read = launch { rad.readFully(out) }
                try {
                    withTimeout(9.seconds) { while (access.reads.value == 0) delay(1) }
                    read.cancel()
                    // Time for a cancellation to resume the reader while the read still runs.
                    delay(20)
                    assertFalse(read.isCompleted, "Cancellation released a destination in use")
                } finally {
                    access.open.value = 1
                }
                read.join()
                assertNotEquals(caller, access.readThread.value)
                assertEquals(caller, Worker.current.id)
                assertContentEquals(data.copyOf(16), out)
            }
        }
    }
}
