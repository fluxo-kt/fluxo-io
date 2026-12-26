@file:OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)

package fluxo.io.rad.coroutines

import fluxo.io.internal.radOf
import fluxo.io.rad.AsyncRandomAccessData
import fluxo.io.rad.RadContract
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.random.Random
import kotlin.random.nextUInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputc
import platform.posix.getenv
import platform.posix.remove

/** Real worker threads, which the virtual-time tests do not have. */
internal class AsyncFileNativeTest {

    @Test
    fun parallelReadsOfOneFileReturnTheRightBytes() = runBlocking<Unit> {
        val bytes = RadContract.bytes()
        val dir = (getenv("TMPDIR") ?: getenv("TEMP"))?.toKString() ?: "/tmp"
        val path = "$dir/fluxo-io-${Random.nextUInt()}.bin"
        val file = checkNotNull(fopen(path, "wb")) { "Cannot create $path" }
        bytes.forEach { fputc(it.toInt(), file) }
        fclose(file)
        try {
            withTimeout(9.seconds) {
                AsyncRandomAccessData.open(path).use { data ->
                    List(200) { i ->
                        async(Dispatchers.Default) {
                            val out = ByteArray(16)
                            assertEquals(16, data.readFully(out, position = i.toLong()))
                            assertContentEquals(bytes.copyOfRange(i, i + 16), out)
                        }
                    }.awaitAll()
                }
            }
        } finally {
            remove(path)
        }
    }

    /** RED if opening or reading runs on the caller's thread, or the caller resumes elsewhere. */
    @Test
    fun theCallerIsNeverBlocked() = runBlocking<Unit> {
        val caller = Worker.current.id
        val used = mutableListOf<Int>()
        openOn(blockingReads) {
            used += Worker.current.id
            radOf(1, {}) { _, _, _, n -> n.also { used += Worker.current.id } }
        }.use { it.read(ByteArray(1)) }
        assertEquals(caller, Worker.current.id)
        assertEquals(2, used.size)
        used.forEach { assertNotEquals(caller, it) }
    }
}
