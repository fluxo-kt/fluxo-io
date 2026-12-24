@file:JvmMultifileClass
@file:JvmName("Rad")
@file:Suppress("FunctionName")

package fluxo.io.rad

import fluxo.io.internal.Blocking
import fluxo.io.util.closeOnFailure
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile


/**
 * Creates a new [RandomAccessData] instance backed by the given [RandomAccessFile].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * Hand over exclusive use of the file cursor. Reads through the same data and its shared handles
 * are serialized, and closing the last handle releases the file.
 *
 * @param data the underlying [RandomAccessFile]
 * @param offset the offset of the section
 * @param size the optional length of the section, the rest of the file by default.
 */
@Blocking
@JvmOverloads
@JvmName("forRandomAccessFile")
public fun RandomAccessFileRadAccessor(
    data: RandomAccessFile,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData {
    val sourceSize = data.length()
    val length = if (size == REST_OF_DATA) sourceSize - offset else size
    return RandomAccessFileRad(data, offset, length, sourceSize)
}

/**
 * Creates a new [RandomAccessFile]-based [RandomAccessData] instance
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
 *
 * @throws IllegalArgumentException if the file doesn't exist
 */
@Blocking
@JvmOverloads
@JvmName("forRandomAccessFile")
@Throws(FileNotFoundException::class)
public fun RandomAccessFileRadAccessor(
    data: File,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
): RandomAccessData = RandomAccessFile(data, "r").closeOnFailure {
    RandomAccessFileRadAccessor(it, offset = offset, size = size)
}
