package fluxo.io.nio

import androidx.annotation.RequiresApi
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousFileChannel
import java.nio.channels.AsynchronousServerSocketChannel
import java.nio.channels.AsynchronousSocketChannel
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.rules.TemporaryFolder


@RequiresApi(26)
@Suppress("BlockingMethodInNonBlockingContext", "UseSdkSuppress")
class CoroutineAsynchronousChannelTest {

    @Rule
    @JvmField
    val tmpDir: TemporaryFolder = TemporaryFolder()

    @Test
    fun fileReadsAndWritesRespectPositions(): Unit = runBlocking {
        val inputFile = tmpDir.newFile()
        val outputFile = tmpDir.newFile()
        inputFile.writeBytes(byteArrayOf(91, 13, -1, 43, 69))
        outputFile.writeBytes(byteArrayOf(5, 6, 7, 8, 9))

        withTimeout(5_000) {
            AsynchronousFileChannel.open(inputFile.toPath()).use { input ->
                AsynchronousFileChannel.open(
                    outputFile.toPath(), StandardOpenOption.WRITE,
                ).use { output ->
                    val buffer = ByteBuffer.allocate(3)
                    var position = 1L
                    while (buffer.hasRemaining()) {
                        val read = input.aRead(buffer, position)
                        assertTrue(read > 0, "input ended at $position")
                        position += read
                    }
                    buffer.flipCompat()
                    position = 2L
                    while (buffer.hasRemaining()) {
                        val written = output.aWrite(buffer, position)
                        assertTrue(written > 0, "write stalled at $position")
                        position += written
                    }
                }
            }
        }
        assertContentEquals(byteArrayOf(5, 6, 13, -1, 43), outputFile.readBytes())
    }

    @Test
    fun fileLocksExcludeOverlappingRangesUntilReleased(): Unit = runBlocking {
        val file = tmpDir.newFile().toPath()
        withTimeout(5_000) {
            AsynchronousFileChannel.open(file, StandardOpenOption.WRITE).use { channel ->
                FileChannel.open(file, StandardOpenOption.WRITE).use { other ->
                    channel.aLock().use {
                        assertFailsWith<OverlappingFileLockException> {
                            other.tryLock(0, 1, false)?.close()
                        }
                    }
                    channel.aLock(4, 2, shared = false).use {
                        assertNotNull(other.tryLock(0, 4, false)).close()
                        assertFailsWith<OverlappingFileLockException> {
                            other.tryLock(5, 1, false)?.close()
                        }
                    }
                    assertNotNull(other.tryLock(4, 2, false)).close()
                }
            }
        }
    }

    @Test
    fun loopbackTransfersBytesAndReportsPeerEof(): Unit = runBlocking {
        withTimeout(5_000) {
            val payload = byteArrayOf(91, -1, 43)
            AsynchronousServerSocketChannel.open().use { server ->
                server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
                val sender = launch {
                    server.aAccept().use { peer ->
                        val buffer = ByteBuffer.wrap(payload)
                        while (buffer.hasRemaining()) assertTrue(peer.aWrite(buffer) > 0)
                    }
                }
                AsynchronousSocketChannel.open().use { client ->
                    client.aConnect(server.localAddress)
                    val buffer = ByteBuffer.allocate(payload.size)
                    while (buffer.hasRemaining()) {
                        assertTrue(client.aRead(buffer) > 0, "peer closed before sending all bytes")
                    }
                    assertContentEquals(payload, buffer.array())
                    assertEquals(-1, client.aRead(ByteBuffer.allocate(1)))
                }
                sender.join()
            }
        }
    }

    @Test
    fun cancellingPendingAcceptClosesTheListeningSocket(): Unit = runBlocking {
        withTimeout(5_000) {
            AsynchronousServerSocketChannel.open().use { server ->
                server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
                // Start on this thread so accept is pending before cancellation, with no peer.
                val accept = launch(start = CoroutineStart.UNDISPATCHED) {
                    server.aAccept().close()
                }
                accept.cancelAndJoin()
                assertFalse(server.isOpen, "cancelled accept left its server socket open")
            }
        }
    }
}
