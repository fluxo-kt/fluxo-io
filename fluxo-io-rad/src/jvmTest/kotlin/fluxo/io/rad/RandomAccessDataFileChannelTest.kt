package fluxo.io.rad

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Tests for [RadFileChannelAccessor] and the default `RandomAccessData.open` it backs.
 */
@RunWith(Parameterized::class)
internal class RandomAccessDataFileChannelTest(
    factory: (File) -> RandomAccessData,
) : AbstractRandomAccessDataTest(factory) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters
        fun data() = arrayOf<(File) -> RandomAccessData>(
            { RadFileChannelAccessor(it) },
            { RadFileChannelAccessor(it.inputStream()) },
            { RadFileChannelAccessor(it.inputStream().channel) },
            { RadFileChannelAccessor(it.inputStream().fd) },
            { RadFileChannelAccessor(RandomAccessFile(it, "r").channel) },
            { RadFileChannelAccessor(RandomAccessFile(it, "r").fd) },
            { RandomAccessData.open(it) },
            { RandomAccessData.open(it.toPath()) },
        ).asList()
    }

    /** `java.io` throws FileNotFoundException, NIO `NoSuchFileException`: both IOExceptions. */
    @Test
    fun fileExists() {
        assertFailsWith<IOException> {
            factory(File("/does/not/exist"))
        }
    }

}
