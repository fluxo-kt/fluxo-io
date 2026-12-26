package fluxo.io.benchmarks

import java.io.File
import java.lang.management.BufferPoolMXBean
import java.lang.management.ManagementFactory
import java.nio.file.Files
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

/** One operation is 256 reads from coroutines, at random positions of a file opened beforehand. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
class SuspendingReadBenchmark {
    @Param("ON_CALLER", "AS_ASYNC", "AS_ASYNC_WITH_CONTEXT", "ASYNC_CHANNEL")
    var source: String = ""

    @Param("1", "64")
    var readers: Int = 0

    @Param("4096", "65536", "1048576")
    var bufferSize: Int = 0

    private var deleteAfterClose: File? = null
    private lateinit var opened: SuspendingFile
    private lateinit var positions: LongArray

    @Setup
    fun open() {
        // Every read is a full one, so each source moves the same bytes.
        positions = ReadWorkloads.randomPositions(FILE_SIZE - bufferSize).copyOf(READS)
        val reader = SuspendingSource.valueOf(source)
        // Keep only the open handle. A killed fork skips teardown, and retaining DataFile
        // would pin a second copy of the input on the heap for the whole trial.
        val file = DataFile(null, FILE_SIZE).file
        try {
            opened = reader.open(file)
        } finally {
            // Some filesystems refuse deletion until the reader closes.
            if (!file.delete()) deleteAfterClose = file
        }
    }

    @TearDown
    fun close() {
        try {
            opened.use { reportDirectMemory() }
        } finally {
            deleteAfterClose?.let { Files.deleteIfExists(it.toPath()) }
        }
    }

    private fun reportDirectMemory() {
        // Heap figures miss it: the JDK reads into a heap array through a direct buffer of that
        // size and keeps it per thread. JDK 25 leaves those buffers out of this counter.
        val direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean::class.java)
            .first { it.name == "direct" }.memoryUsed
        println(
            "direct memory held: $direct B, source=$source readers=$readers bufferSize=$bufferSize",
        )
    }

    @Benchmark
    fun read(): Long {
        val bytes = readSuspending(opened, positions, readers, bufferSize)
        check(bytes == READS.toLong() * bufferSize) { "read only $bytes bytes" }
        return bytes
    }

    private companion object {
        private const val FILE_SIZE = 32 * 1024 * 1024
        private const val READS = 256
    }
}
