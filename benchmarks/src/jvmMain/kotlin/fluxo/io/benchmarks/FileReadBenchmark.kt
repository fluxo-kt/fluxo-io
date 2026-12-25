package fluxo.io.benchmarks

import java.io.File
import java.nio.ByteBuffer
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown

private const val MEGABYTE = 1024 * 1024

/** One file for a whole trial; its bytes are in the page cache after the first read. */
@State(Scope.Benchmark)
class FileState {
    @Param("10")
    var megabytes: Int = 0

    @Param(
        "AUTOMATIC", "BYTE_ARRAY", "MAPPED", "FILE_CHANNEL", "SEEKABLE_CHANNEL", "STREAMS",
        "RANDOM_ACCESS_FILE",
    )
    var source: String = ""

    lateinit var chosen: Source
    lateinit var data: DataFile

    @Setup
    fun create() {
        chosen = Source.valueOf(source)
        data = DataFile(null, megabytes * MEGABYTE)
    }

    @TearDown
    fun delete() = data.delete()
}

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class ReadAllBenchmark {
    @Benchmark
    fun readAll(file: FileState): Int = ReadWorkloads.readAll(file.chosen, file.data)
}

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class CopyBenchmark {
    @Param("8192", "16384", "32768", "65536", "131072", "262144")
    var bufferSize: Int = 0

    @Param("STREAM", "CHANNEL_HEAP", "CHANNEL_DIRECT")
    var target: String = ""

    private lateinit var output: File

    @Setup
    fun create() {
        output = File.createTempFile("fluxo-io-benchmark-copy", ".bin")
    }

    @TearDown
    fun delete() {
        output.delete()
    }

    @Benchmark
    fun copy(file: FileState): Long =
        ReadWorkloads.copy(file.chosen, file.data, output, CopyTarget.valueOf(target), bufferSize)
}

/** One operation is 3,000 reads at random positions. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class RandomReadBenchmark {
    @Param("8192", "16384", "32768", "65536", "131072", "262144")
    var bufferSize: Int = 0

    private lateinit var positions: LongArray
    private lateinit var array: ByteArray
    private lateinit var direct: ByteBuffer

    @Setup
    fun create(file: FileState) {
        positions = ReadWorkloads.randomPositions(file.data.bytes.size)
        array = ByteArray(bufferSize)
        direct = ByteBuffer.allocateDirect(bufferSize)
    }

    @Benchmark
    fun intoArray(file: FileState): Long =
        ReadWorkloads.readAt(file.chosen, file.data, positions, array)

    @Benchmark
    fun intoDirectBuffer(file: FileState): Long =
        ReadWorkloads.readAt(file.chosen, file.data, positions, direct)
}
