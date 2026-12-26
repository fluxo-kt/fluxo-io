package fluxo.io.benchmarks

import androidx.annotation.RequiresApi
import fluxo.io.rad.RadAsyncFileChannelAccessor
import fluxo.io.rad.RadByteArrayAccessor
import fluxo.io.rad.RadByteBufferAccessor
import fluxo.io.rad.RadFileChannelAccessor
import fluxo.io.rad.RadSeekableByteChannelAccessor
import fluxo.io.rad.RandomAccessData
import fluxo.io.rad.RandomAccessFileRadAccessor
import fluxo.io.rad.StreamFactoryRadAccessor
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

internal inline fun newBenchmarkInput(directory: File?, fill: (File) -> Unit): File {
    val file = File.createTempFile("fluxo-io-benchmark", ".bin", directory)
    // A failed setup never reaches the benchmark's teardown.
    return runCatching { file.also(fill) }.onFailure { file.delete() }.getOrThrow()
}

/** A file of random bytes, which no layer can compress, and the same bytes in memory. */
class DataFile(directory: File?, size: Int) {
    val bytes: ByteArray = Random(SEED).nextBytes(size)
    val file: File = newBenchmarkInput(directory) { it.writeBytes(bytes) }

    fun delete() {
        file.delete()
    }

    companion object {
        fun fileOnly(size: Int): File = newBenchmarkInput(null) { file ->
            // Match Random.nextBytes(size) exactly. Calling it once per block consumes
            // an extra random word at each boundary, even for a zero-byte tail.
            val random = Random(SEED)
            val block = ByteBuffer.allocate(256 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            val words = block.asIntBuffer()
            file.outputStream().use { out ->
                repeat(size / block.capacity()) {
                    repeat(words.capacity()) { i -> words.put(i, random.nextInt()) }
                    out.write(block.array())
                }
                val tail = size % block.capacity()
                if (tail != 0) out.write(random.nextBytes(block.array(), 0, tail), 0, tail)
            }
        }
    }
}

/** Every way the library can read a file. */
enum class Source(val open: (DataFile) -> RandomAccessData) {
    /** What an application gets when it does not choose. */
    AUTOMATIC({ RandomAccessData.open(it.file) }),

    /** The upper bound: the bytes are in memory already. */
    BYTE_ARRAY({ RadByteArrayAccessor(it.bytes) }),
    MAPPED({ RadByteBufferAccessor(it.file) }),
    FILE_CHANNEL({ RadFileChannelAccessor(it.file) }),
    SEEKABLE_CHANNEL({ RadSeekableByteChannelAccessor(it.file) }),
    STREAMS({ StreamFactoryRadAccessor(it.file) }),
    RANDOM_ACCESS_FILE({ RandomAccessFileRadAccessor(it.file) }),

    /** Not in the default lists: the slowest source, and it can run out of direct memory. */
    @RequiresApi(26)
    @Suppress("DEPRECATION")
    ASYNC_CHANNEL({ RadAsyncFileChannelAccessor(it.file) }),
}

/** Where [ReadWorkloads.copy] writes, and through which buffer when the source needs one. */
enum class CopyTarget { STREAM, CHANNEL_HEAP, CHANNEL_DIRECT }

/**
 * The measured work. Each call opens the source and closes it again, so a source that is quick to
 * read but slow to open cannot look good.
 */
object ReadWorkloads {

    fun readAll(source: Source, data: DataFile): Int =
        source.open(data).use { it.readAllBytes().size }

    fun copy(
        source: Source, data: DataFile, output: File, target: CopyTarget, bufferSize: Int,
    ): Long = source.open(data).use { rad ->
        FileOutputStream(output).use { out ->
            when (target) {
                CopyTarget.STREAM -> rad.transferTo(out, bufferSize)
                CopyTarget.CHANNEL_HEAP -> rad.transferTo(out.channel, bufferSize, false)
                CopyTarget.CHANNEL_DIRECT -> rad.transferTo(out.channel, bufferSize, true)
            }
        }
    }

    /** Reads up to a full [destination] at each of [positions]; returns the bytes read. */
    fun readAt(
        source: Source, data: DataFile, positions: LongArray, destination: ByteArray,
    ): Long = source.open(data).use { rad ->
        positions.sumOf { rad.read(destination, it).toLong() }
    }

    fun readAt(
        source: Source, data: DataFile, positions: LongArray, destination: ByteBuffer,
    ): Long = source.open(data).use { rad ->
        positions.sumOf {
            // `Buffer`, not `ByteBuffer`: Java 9 overrides clear(), which Java 8 lacks.
            (destination as java.nio.Buffer).clear()
            rad.read(destination, it).toLong()
        }
    }

    /** The same positions on every run and for every source. */
    fun randomPositions(size: Int, count: Int = RANDOM_READS): LongArray {
        val random = Random(SEED)
        return LongArray(count) { random.nextInt(size).toLong() }
    }

    private const val RANDOM_READS = 3000
}

private const val SEED = 20_210_408
