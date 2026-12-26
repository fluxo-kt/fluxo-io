package fluxo.io.rad.coroutines

import fluxo.io.internal.radOf
import fluxo.io.rad.AsyncRandomAccessData
import fluxo.io.rad.RadContract
import fluxo.io.rad.RandomAccessData
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.runBlocking

internal class AsyncFileJvmTest {

    /** The shared table of read rules, over a real file and through both reads. */
    @Test
    fun fileReadsFollowTheContract() {
        val file = File.createTempFile("fluxo-io", ".bin").apply { writeBytes(RadContract.bytes()) }
        try {
            RandomAccessData.open(file).use { rad ->
                RadContract.verifyPositionalRead(rad) { array, position ->
                    runBlocking { share().asAsync().use { it.read(array, position) } }
                }
                RadContract.verifyPositionalRead(rad) { array, position ->
                    runBlocking { share().asAsync().use { it.readFully(array, position) } }
                }
            }
            runBlocking {
                AsyncRandomAccessData.open(file.path).use { data ->
                    val out = ByteArray(RadContract.bytes().size)
                    assertEquals(out.size, data.readFully(out))
                    assertEquals(RadContract.bytes().toList(), out.toList())
                }
            }
        } finally {
            file.delete()
        }
    }

    /** RED if opening or reading runs on the caller's thread, or the caller resumes elsewhere. */
    @Test
    fun theCallerIsNeverBlocked() {
        val used = mutableListOf<Thread>()
        runBlocking {
            val caller = Thread.currentThread()
            openOn(blockingReads) {
                used += Thread.currentThread()
                radOf(1, {}) { _, _, _, n -> n.also { used += Thread.currentThread() } }
            }.use { it.read(ByteArray(1)) }
            assertEquals(caller, Thread.currentThread())
            assertEquals(2, used.size)
            used.forEach { assertNotEquals(caller, it) }
        }
    }
}
