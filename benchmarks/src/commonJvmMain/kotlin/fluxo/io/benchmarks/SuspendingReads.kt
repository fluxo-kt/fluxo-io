@file:Suppress("InjectDispatcher") // The dispatcher is part of what is measured.

package fluxo.io.benchmarks

import androidx.annotation.RequiresApi
import fluxo.io.nio.aRead
import fluxo.io.rad.RandomAccessData
import fluxo.io.rad.asAsync
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousFileChannel
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** One positional read of a file opened once, as a suspending call. */
fun interface SuspendingRead {
    suspend fun read(destination: ByteArray, position: Long): Int
}

/** A file opened for suspending reads; closing it releases the file. */
class SuspendingFile(
    private val opened: AutoCloseable, reads: SuspendingRead,
) : SuspendingRead by reads, AutoCloseable by opened

/** The ways to read a file from a coroutine, each opened as an application would. */
enum class SuspendingSource(val open: (File) -> SuspendingFile) {
    /** The floor: reads on the caller's thread, which no real coroutine may do. */
    ON_CALLER({ file ->
        val rad = RandomAccessData.open(file)
        SuspendingFile(rad) { to, at -> rad.read(to, at) }
    }),

    /** Standard library only: a cancelled caller's queued read still runs. */
    AS_ASYNC({ file ->
        val rad = RandomAccessData.open(file).asAsync(Dispatchers.IO)
        SuspendingFile(rad) { to, at -> rad.read(to, at) }
    }),

    /** Skips a cancelled caller's queued read. */
    AS_ASYNC_WITH_CONTEXT({ file ->
        val rad = RandomAccessData.open(file)
            .asAsync { read -> withContext(Dispatchers.IO) { read() } }
        SuspendingFile(rad) { to, at -> rad.read(to, at) }
    }),

    /** The JDK's asynchronous file channel through `aRead`. */
    @RequiresApi(26)
    ASYNC_CHANNEL({ file ->
        val channel = AsynchronousFileChannel.open(file.toPath(), StandardOpenOption.READ)
        SuspendingFile(channel) { to, at -> channel.aRead(ByteBuffer.wrap(to), at) }
    }),
}

/** [readers] coroutines share the [positions] of one open file; returns the bytes read. */
fun readSuspending(
    source: SuspendingRead, positions: LongArray, readers: Int, bufferSize: Int,
): Long = runBlocking(Dispatchers.Default) {
    List(readers) { reader ->
        async {
            val destination = ByteArray(bufferSize)
            var total = 0L
            for (i in reader until positions.size step readers) {
                total += source.read(destination, positions[i])
            }
            total
        }
    }.awaitAll().sum()
}
