@file:Suppress("DEPRECATION")

package fluxo.io.rad

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousFileChannel
import java.nio.channels.CompletionHandler
import java.nio.channels.FileLock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.TimeoutException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** A blocking read promises [IOException]; Java callers cannot catch another checked exception. */
internal class RadAsyncReadFailureTest {

    @Test
    fun aReadFailsOnlyWithWhatItDeclares() {
        val allowed = listOf(IOException("io"), IllegalStateException("state"), Error("error"))
        for (declared in allowed) {
            val thrown = assertFailsWith<Throwable> { read(declared) }
            assertSame(declared, thrown)
        }
        val checked = TimeoutException("storage")
        assertSame(checked, assertFailsWith<IOException> { read(checked) }.cause)
    }

    private fun read(failure: Throwable) =
        RadAsyncFileChannelAccessor(FailingChannel(failure)).use { it.read(ByteArray(4)) }

    private class FailingChannel(private val failure: Throwable) : AsynchronousFileChannel() {
        override fun size() = 4L
        override fun isOpen() = true
        override fun close() = Unit

        override fun read(dst: ByteBuffer, position: Long): Future<Int> =
            CompletableFuture<Int>().apply { completeExceptionally(failure) }

        override fun <A> read(
            dst: ByteBuffer, position: Long, attachment: A, handler: CompletionHandler<Int, in A>,
        ) = handler.failed(failure, attachment)

        override fun truncate(size: Long) = unused()
        override fun force(metaData: Boolean) = unused()
        override fun tryLock(position: Long, size: Long, shared: Boolean) = unused()
        override fun lock(position: Long, size: Long, shared: Boolean) = unused()
        override fun <A> lock(
            position: Long, size: Long, shared: Boolean,
            attachment: A, handler: CompletionHandler<FileLock, in A>,
        ) = unused()

        override fun write(src: ByteBuffer, position: Long) = unused()
        override fun <A> write(
            src: ByteBuffer, position: Long, attachment: A, handler: CompletionHandler<Int, in A>,
        ) = unused()

        private fun unused(): Nothing = throw UnsupportedOperationException()
    }
}
