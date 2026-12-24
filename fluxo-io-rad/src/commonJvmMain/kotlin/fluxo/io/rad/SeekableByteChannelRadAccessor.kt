@file:JvmMultifileClass
@file:JvmName("Rad")
@file:Suppress("FunctionName")

package fluxo.io.rad

import androidx.annotation.RequiresApi
import fluxo.io.internal.Blocking
import fluxo.io.util.closeOnFailure
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.channels.SeekableByteChannel


/**
 * Creates a new [RandomAccessData] instance backed by the given NIO [SeekableByteChannel].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * **WARNING:
 * This implementation uses [synchronized] blocks to ensure thread safety!*
 *
 * @param data the underlying [SeekableByteChannel]
 * @param offset the offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 * @param resources the optional resources to close when finished
 *
 * @see java.nio.channels.FileChannel
 * @see jdk.nio.zipfs.ByteArrayChannel
 */
@Blocking
@RequiresApi(24)
@JvmOverloads
@JvmName("forSeekableByteChannel")
public fun RadSeekableByteChannelAccessor(
    data: SeekableByteChannel,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
    vararg resources: AutoCloseable = arrayOf(data),
): RandomAccessData {
    // Both the view and its range check must see the same size if the backing file shrinks.
    val sourceSize = data.size()
    val length = if (size == REST_OF_DATA) sourceSize - offset else size
    return SeekableByteChannelRad(data, offset, length, resources, sourceSize)
}

/**
 * Creates a new [SeekableByteChannel]-based [RandomAccessData] instance
 * from the given [FileInputStream].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * **WARNING:
 * This implementation uses [synchronized] blocks to ensure thread safety!*
 *
 * @param data the underlying [FileInputStream]
 * @param offset the optional offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 */
@Blocking
@RequiresApi(24)
@JvmOverloads
@JvmName("forSeekableByteChannel")
public fun RadSeekableByteChannelAccessor(
    data: FileInputStream,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData {
    val channel = data.channel
    return RadSeekableByteChannelAccessor(channel, offset = offset, size = size, channel, data)
}

/**
 * Creates a new [SeekableByteChannel]-based [RandomAccessData] instance
 * for the given [File].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * **WARNING:
 * This implementation uses [synchronized] blocks to ensure thread safety!*
 *
 * @param data the underlying [File]
 * @param offset the optional offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 */
@Blocking
@RequiresApi(24)
@JvmOverloads
@JvmName("forSeekableByteChannel")
public fun RadSeekableByteChannelAccessor(
    data: File,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData = FileInputStream(data).closeOnFailure {
    RadSeekableByteChannelAccessor(it, offset = offset, size = size)
}

/**
 * Creates a new [SeekableByteChannel]-based [RandomAccessData] instance
 * from the given [FileDescriptor].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * **WARNING:
 * This implementation uses [synchronized] blocks to ensure thread safety!*
 *
 * @param data the underlying [FileDescriptor]
 * @param offset the optional offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 */
@Blocking
@RequiresApi(24)
@JvmOverloads
@JvmName("forSeekableByteChannel")
public fun RadSeekableByteChannelAccessor(
    data: FileDescriptor,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData =
    RadSeekableByteChannelAccessor(FileInputStream(data), offset = offset, size = size)
