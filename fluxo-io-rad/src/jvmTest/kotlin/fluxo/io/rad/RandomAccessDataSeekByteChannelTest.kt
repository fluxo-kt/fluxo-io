package fluxo.io.rad

import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertFailsWith
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Tests for [RadSeekableByteChannelAccessor].
 */
@RequiresApi(24)
@Suppress("UseSdkSuppress")
@RunWith(Parameterized::class)
internal class RadSeekableByteChannelAccessorTest(
    factory: (File) -> RandomAccessData,
) : AbstractRandomAccessDataTest(factory) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters
        fun data() = arrayOf<(File) -> RandomAccessData>(
            { RadSeekableByteChannelAccessor(it) },
            { RadSeekableByteChannelAccessor(it.inputStream()) },
            { RadSeekableByteChannelAccessor(it.inputStream().channel) },
            { RadSeekableByteChannelAccessor(it.inputStream().fd) },
            { RadSeekableByteChannelAccessor(RandomAccessFile(it, "r").channel) },
            { RadSeekableByteChannelAccessor(RandomAccessFile(it, "r").fd) },
        ).asList()
    }


    @Test
    fun fileExists() {
        assertFailsWith<FileNotFoundException> {
            factory(File("/does/not/exist"))
        }
    }

}
