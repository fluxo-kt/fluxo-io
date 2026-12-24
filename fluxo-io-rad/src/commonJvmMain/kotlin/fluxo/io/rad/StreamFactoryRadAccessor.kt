@file:JvmMultifileClass
@file:JvmName("Rad")
@file:Suppress("FunctionName")

package fluxo.io.rad

import fluxo.io.internal.Blocking
import fluxo.io.rad.StreamFactoryRad.ByteChannelFactory
import fluxo.io.rad.StreamFactoryRad.DataInputFactory
import fluxo.io.rad.StreamFactoryRad.InputStreamFactory
import fluxo.io.util.checkOffsetAndCount
import java.io.DataInput
import java.io.File
import java.io.InputStream
import java.nio.channels.ReadableByteChannel


private const val DEFAULT_MAX_POOL_SIZE = 15


/**
 * Creates a new [RandomAccessData] instance based on the [InputStream] Factory
 * from the given [File].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param data the underlying [File]
 * @param offset the offset of the section
 * @param size the length of the section
 * @param maxPoolSize the maximum number of idle streams to retain, zero to disable reuse
 */
@Blocking
@JvmOverloads
@JvmName("forStreamFactory")
public fun StreamFactoryRadAccessor(
    data: File,
    offset: Long = 0L,
    size: Long = REST_OF_DATA,
    maxPoolSize: Int = DEFAULT_MAX_POOL_SIZE,
): RandomAccessData {
    val fullSize = data.length()
    val size0 = if (size == REST_OF_DATA) fullSize - offset else size
    val factory = InputStreamFactory(fullSize, data::inputStream)
    return StreamFactoryRad(factory, offset = offset, size = size0, maxPoolSize = maxPoolSize)
}

/**
 * Creates a new [RandomAccessData] instance based on the given [InputStream] [factory].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param fullSize the size of the underlying data
 * @param offset the offset of the section
 * @param size the length of the section
 * @param maxPoolSize the maximum number of idle streams to retain, zero to disable reuse
 * @param factory the [InputStream] factory
 */
@Blocking
@JvmOverloads
@JvmName("forInputStreamFactory")
public fun StreamFactoryRadAccessor(
    fullSize: Long,
    offset: Long = 0L,
    size: Long = fullSize - offset,
    maxPoolSize: Int = DEFAULT_MAX_POOL_SIZE,
    factory: () -> InputStream,
): RandomAccessData {
    checkOffsetAndCount(fullSize, offset, size)
    return StreamFactoryRad(
        factory = InputStreamFactory(fullSize, factory),
        offset = offset,
        size = size,
        maxPoolSize = maxPoolSize,
    )
}

/**
 * Creates a new [RandomAccessData] instance based on the given [DataInput] [factory].
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param fullSize the size of the underlying data
 * @param offset the offset of the section
 * @param size the length of the section
 * @param maxPoolSize the maximum number of idle streams to retain, zero to disable reuse
 * @param factory the [DataInput] factory
 */
@Blocking
@JvmOverloads
@JvmName("forDataInputFactory")
public fun DataInputFactoryRadAccessor(
    fullSize: Long,
    offset: Long = 0L,
    size: Long = fullSize - offset,
    maxPoolSize: Int = DEFAULT_MAX_POOL_SIZE,
    factory: () -> DataInput,
): RandomAccessData {
    checkOffsetAndCount(fullSize, offset, size)
    return StreamFactoryRad(
        factory = DataInputFactory(fullSize, factory),
        offset = offset,
        size = size,
        maxPoolSize = maxPoolSize,
    )
}

/**
 * Creates a new [RandomAccessData] instance from a blocking [ReadableByteChannel] [factory].
 * Channels that return zero while waiting for readiness need a different adapter.
 *
 * **WARNING: Remember to close the [RandomAccessData] when finished
 * to properly release resources!*
 *
 * @param fullSize the size of the underlying data
 * @param offset the offset of the section
 * @param size the length of the section
 * @param maxPoolSize the maximum number of idle streams to retain, zero to disable reuse
 * @param factory the NIO [ReadableByteChannel] factory
 */
@Blocking
@JvmOverloads
@JvmName("forByteChannelFactory")
public fun ByteChannelFactoryRadAccessor(
    fullSize: Long,
    offset: Long = 0L,
    size: Long = fullSize - offset,
    maxPoolSize: Int = DEFAULT_MAX_POOL_SIZE,
    factory: () -> ReadableByteChannel,
): RandomAccessData {
    checkOffsetAndCount(fullSize, offset, size)
    return StreamFactoryRad(
        factory = ByteChannelFactory(fullSize, factory),
        offset = offset,
        size = size,
        maxPoolSize = maxPoolSize,
    )
}
