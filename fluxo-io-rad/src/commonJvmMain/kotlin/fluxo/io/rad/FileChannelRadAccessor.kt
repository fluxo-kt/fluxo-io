@file:JvmMultifileClass
@file:JvmName("Rad")
@file:Suppress("FunctionName")

package fluxo.io.rad

import fluxo.io.internal.Blocking
import fluxo.io.util.closeOnFailure
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.channels.FileChannel


/**
 * Creates a new [RandomAccessData] instance backed by the given [FileChannel].
 *
 * Interrupting a thread during a read closes [data] for every handle, and a channel passed in
 * cannot be opened again. Prefer `RandomAccessData.open(file)`, which survives that.
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param data the underlying [FileChannel]
 * @param offset the offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 * @param resources the optional resources to close when finished
 */
@Blocking
@JvmOverloads
@JvmName("forFileChannel")
public fun RadFileChannelAccessor(
    data: FileChannel,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
    vararg resources: AutoCloseable = arrayOf(data),
): RandomAccessData {
    // Derive and validate the range against the same size, even if the file shrinks.
    val sourceSize = data.size()
    val length = if (size == REST_OF_DATA) sourceSize - offset else size
    return FileChannelRad(
        PassedChannel(data), offset, length, resources, sourceSize,
    )
}

/** Reads the open file of [owner], which the last handle closes. Survives interrupted readers. */
internal fun fileRad(
    owner: FileInputStream, offset: Long = 0L, size: Long = REST_OF_DATA,
): RandomAccessData {
    val sourceSize = owner.channel.size()
    val length = if (size == REST_OF_DATA) sourceSize - offset else size
    val channels = ChannelPerReader(owner.fd)
    return FileChannelRad(channels, offset, length, arrayOf(owner), sourceSize)
}

/**
 * Creates a new [FileChannel]-based [RandomAccessData] instance
 * from the given [FileInputStream].
 *
 * Interrupting a thread during a read closes the stream's channel for every handle. Prefer
 * `RandomAccessData.open(file)`, which survives that.
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param data the underlying [FileInputStream]
 * @param offset the optional offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 */
@Blocking
@JvmOverloads
@JvmName("forFileChannel")
public fun RadFileChannelAccessor(
    data: FileInputStream,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData {
    val channel = data.channel
    return RadFileChannelAccessor(channel, offset = offset, size = size, channel, data)
}

/**
 * Creates a new [FileChannel]-based [RandomAccessData] instance
 * for the given [File].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param data the underlying [File]
 * @param offset the optional offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 */
@Blocking
@JvmOverloads
@JvmName("forFileChannel")
public fun RadFileChannelAccessor(
    data: File,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData = FileInputStream(data).closeOnFailure { fileRad(it, offset, size) }

/**
 * Creates a new [FileChannel]-based [RandomAccessData] instance
 * from the given [FileDescriptor].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param data the underlying [FileDescriptor]
 * @param offset the optional offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 */
@Blocking
@JvmOverloads
@JvmName("forFileChannel")
public fun RadFileChannelAccessor(
    data: FileDescriptor,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData = fileRad(FileInputStream(data), offset, size)
