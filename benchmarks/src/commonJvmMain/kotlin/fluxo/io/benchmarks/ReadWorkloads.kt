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
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

// Capture the chosen backing once, outside measurement. Opening it still costs each operation.
class ReadInput internal constructor(
    val size: Int, private val file: File?, val open: () -> RandomAccessData,
) : Closeable {
    override fun close() {
        file?.delete()
    }

    companion object {
        fun fileOnly(size: Int, directory: File? = null): File {
            // Match Random.nextBytes(size) exactly. Calling it once per block consumes
            // an extra random word at each boundary, even for a zero-byte tail.
            val random = Random(SEED)
            val block = ByteBuffer.allocate(256 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            val words = block.asIntBuffer()
            val file = File.createTempFile("fluxo-io-benchmark", ".bin", directory)
            // A failed setup never reaches the benchmark's teardown.
            return runCatching {
                file.outputStream().use { out ->
                    repeat(size / block.capacity()) {
                        repeat(words.capacity()) { i -> words.put(i, random.nextInt()) }
                        out.write(block.array())
                    }
                    val tail = size % block.capacity()
                    if (tail != 0) out.write(random.nextBytes(block.array(), 0, tail), 0, tail)
                }
                file
            }.onFailure { file.delete() }.getOrThrow()
        }
    }
}

/** Every way the library can read a file. */
enum class Source(private val openFile: ((File) -> RandomAccessData)?) {
    /** What an application gets when it does not choose. */
    AUTOMATIC({ RandomAccessData.open(it) }),

    /** The upper bound: the bytes are in memory already. */
    BYTE_ARRAY(null),
    MAPPED({ RadByteBufferAccessor(it) }),
    FILE_CHANNEL({ RadFileChannelAccessor(it) }),
    SEEKABLE_CHANNEL({ RadSeekableByteChannelAccessor(it) }),
    STREAMS({ StreamFactoryRadAccessor(it) }),
    RANDOM_ACCESS_FILE({ RandomAccessFileRadAccessor(it) }),

    /** Not in the default lists: the slowest source, and it can run out of direct memory. */
    @RequiresApi(26)
    @Suppress("DEPRECATION")
    ASYNC_CHANNEL({ RadAsyncFileChannelAccessor(it) });

    fun prepare(size: Int, directory: File? = null): ReadInput {
        if (openFile == null) {
            val bytes = Random(SEED).nextBytes(size)
            return ReadInput(size, null) { RadByteArrayAccessor(bytes) }
        }
        val file = ReadInput.fileOnly(size, directory)
        return ReadInput(size, file) { openFile(file) }
    }
}

/** Where [ReadWorkloads.copy] writes, and through which buffer when the source needs one. */
enum class CopyTarget { STREAM, CHANNEL_HEAP, CHANNEL_DIRECT }

/**
 * The measured work. Each call opens the source and closes it again, so a source that is quick to
 * read but slow to open cannot look good.
 */
object ReadWorkloads {

    fun readAll(data: ReadInput): Int = data.open().use { it.readAllBytes().size }

    fun copy(
        data: ReadInput, output: File, target: CopyTarget, bufferSize: Int,
    ): Long = data.open().use { rad ->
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
        data: ReadInput, positions: LongArray, destination: ByteArray,
    ): Long = data.open().use { rad ->
        positions.sumOf { rad.read(destination, it).toLong() }
    }

    fun readAt(
        data: ReadInput, positions: LongArray, destination: ByteBuffer,
    ): Long = data.open().use { rad ->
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
