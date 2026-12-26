package fluxo.io.benchmarks

import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

private const val DATA_SIZE = 10 * 1024 * 1024

/** The JVM benchmarks' work, on a device, over a file in the app's cache directory. */
open class DeviceBenchmark(source: Source) {
    @get:Rule
    val benchmark: BenchmarkRule = BenchmarkRule()

    private val directory: File =
        InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    protected val data: ReadInput = source.prepare(DATA_SIZE, directory)
    protected val output: File = File(directory, "fluxo-io-benchmark-copy.bin")

    @After
    fun delete() {
        data.close()
        output.delete()
    }

    companion object {
        @JvmStatic
        protected val SOURCES: List<Source> = Source.entries - Source.ASYNC_CHANNEL

        @JvmStatic
        protected val BUFFER_SIZES: List<Int> = List(6) { 8192 shl it }
    }
}

@RunWith(Parameterized::class)
class ReadAllDeviceBenchmark(source: Source) : DeviceBenchmark(source) {
    @Test
    fun readAll() = benchmark.measureRepeated { ReadWorkloads.readAll(data) }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun parameters(): List<Source> = SOURCES
    }
}

@RunWith(Parameterized::class)
class CopyDeviceBenchmark(
    source: Source,
    private val target: CopyTarget,
    private val bufferSize: Int,
) : DeviceBenchmark(source) {
    @Test
    fun copy() = benchmark.measureRepeated {
        ReadWorkloads.copy(data, output, target, bufferSize)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0},{1},{2}")
        fun parameters(): List<Array<Any>> = SOURCES.flatMap { source ->
            CopyTarget.entries.flatMap { target ->
                BUFFER_SIZES.map { arrayOf(source, target, it) }
            }
        }
    }
}

@RunWith(Parameterized::class)
class RandomReadDeviceBenchmark(
    source: Source,
    private val bufferSize: Int,
) : DeviceBenchmark(source) {
    private val positions = ReadWorkloads.randomPositions(DATA_SIZE)

    @Test
    fun intoArray() {
        val array = ByteArray(bufferSize)
        benchmark.measureRepeated { ReadWorkloads.readAt(data, positions, array) }
    }

    @Test
    fun intoDirectBuffer() {
        val buffer = ByteBuffer.allocateDirect(bufferSize)
        benchmark.measureRepeated { ReadWorkloads.readAt(data, positions, buffer) }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0},{1}")
        fun parameters(): List<Array<Any>> =
            SOURCES.flatMap { source -> BUFFER_SIZES.map { arrayOf(source, it) } }
    }
}
