package fluxo.io.rad

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Handles and views on ART: its verifier, atomics and `FileChannel` are not the desktop JVM's. */
internal class AndroidSharedHandleTest {
    @Rule
    @JvmField
    val temporary = TemporaryFolder(InstrumentationRegistry.getInstrumentation().context.cacheDir)

    private val data = ByteArray(100_000) { (it * 31 + 7).toByte() }

    private fun file(): File = temporary.newFile().also { it.writeBytes(data) }

    /** Each task closes its own handle twice: a lost or doubled release breaks another's reads. */
    @Test
    fun parallelSharesReadUntilTheLastOneCloses() {
        val rad = RandomAccessData.open(file())
        val pool = Executors.newFixedThreadPool(8)
        try {
            val shares = List(200) { rad.share() }
            rad.close()
            shares.mapIndexed { i, share ->
                pool.submit(
                    Callable {
                        val out = ByteArray(5000)
                        share.slice(i * 100L).readFully(out)
                        share.close()
                        share.close()
                        assertContentEquals(data.copyOfRange(i * 100, i * 100 + 5000), out)
                        assertFailsWith<IOException> { share.read(out) }
                    },
                )
            }.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun channelViewAnswersLikeAFileChannel() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
        val file = file()
        RandomAccessFile(file, "r").use { expectedFile ->
            RandomAccessData.open(file).use { rad ->
                val expected: SeekableByteChannel = expectedFile.channel
                val actual = rad.asSeekableByteChannel()
                val random = Random(7)
                repeat(500) { step ->
                    val at = random.nextLong(data.size + 100L)
                    val capacity = random.nextInt(9000)
                    val direct = random.nextBoolean()
                    assertEquals(
                        read(expected, at, capacity, direct),
                        read(actual, at, capacity, direct),
                        "step $step: $capacity bytes at $at, direct=$direct",
                    )
                }
                assertEquals(expected.size(), actual.size())
            }
        }
    }
}

// Outside the class: JUnit inspects every method of a test class, and Android 6 lacks this
// channel type.
private fun read(
    channel: SeekableByteChannel, at: Long, capacity: Int, direct: Boolean,
): List<Any> {
    val target = if (direct) ByteBuffer.allocateDirect(capacity) else ByteBuffer.allocate(capacity)
    val count = channel.position(at).read(target)
    (target as Buffer).flip()
    val content = ByteArray(target.remaining()).also(target::get).toList()
    return listOf(count, channel.position(), content)
}
