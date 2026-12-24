// Contains code adapted from Apache-2.0 projects: see NOTICE.

@file:JvmName("BufferUtil")
@file:Suppress("KDocUnresolvedReference")

package fluxo.io.nio

import fluxo.io.LOGGER
import fluxo.io.internal.ANDROID_SDK_INT
import fluxo.io.internal.classForNameOrNull
import fluxo.io.internal.getStaticField
import fluxo.io.internal.invokeStaticMethod
import fluxo.io.internal.reflectionMethodOrNull
import fluxo.io.util.EMPTY_BYTE_ARRAY
import java.lang.reflect.Method
import java.nio.Buffer
import java.nio.ByteBuffer
import java.security.PrivilegedActionException
import java.security.PrivilegedExceptionAction


@JvmField
public val EMPTY_BYTE_BUFFER: ByteBuffer = ByteBuffer.wrap(EMPTY_BYTE_ARRAY)


// Proper cleanup for DirectBuffer
//
// A mapped byte buffer, and the file mapping that it represents remain valid
//  until the buffer itself is garbage-collected.
// Especially important on Windows as memory-mapped file can't be deleted or renamed.
//
// See:
// https://stackoverflow.com/a/5036003/1816338
// https://stackoverflow.com/a/19447758/1816338
// https://bugs.java.com/bugdatabase/view_bug.do?bug_id=4715154
// https://bitbucket.org/vladimir.dolzhenko/gflogger/src/366fd4ee/core/src/main/java/org/gflogger/util/DirectBufferUtils.java
// https://github.com/cddesire/hoss/blob/4a97dc0/src/hdfs/org/apache/hadoop/hdfs/hoss/meta/ByteBufferCleaner.java
// https://github.com/graphhopper/graphhopper/blob/d310f63/core/src/main/java/com/graphhopper/storage/MMapDataAccess.java#L83
// https://github.com/graphhopper/graphhopper/issues/933.

/** `Build.VERSION_CODES.P`; that class is not on the JVM classpath (see `ANDROID_SDK_INT`). */
private const val ANDROID_P = 28

/** `Build.VERSION_CODES.O_MR1`. */
private const val ANDROID_O_MR1 = 27

/**
 * A failed release is only logged, so reads and closes still pass. Prove any change here with
 * `AndroidBufferReleaseTest` on several Android versions, because each takes different branches.
 */
private object BufferUtil0 {

    /** @see sun.nio.ch.DirectBuffer */
    private val DIRECT_BYTE_BUFFER_CLASS: Class<*>?

    /** @see android.os.SharedMemory.unmap(ByteBuffer) */
    private val UNMAP_METHOD: Method?

    /** @see java.nio.NioUtils.freeDirectBuffer(ByteBuffer) */
    private val FREE_DIRECT_BUFFER_METHOD: Method?

    /**
     * @see sun.nio.ch.DirectBuffer.cleaner
     * @see java.nio.DirectByteBuffer.cleaner
     */
    private val CLEANER_METHOD: Method?

    /**
     * @see jdk.internal.ref.Cleaner.clean
     * @see sun.misc.Cleaner.clean
     */
    private val CLEAN_METHOD: Method?

    /**
     * @see sun.nio.ch.DirectBuffer.attachment
     * @see sun.nio.ch.DirectBuffer.viewedBuffer
     */
    private val ATTACHMENT_METHOD: Method?

    /**
     * @see jdk.internal.misc.Unsafe.invokeCleaner
     * @see sun.misc.Unsafe.invokeCleaner
     */
    private val UNSAFE_CLEAN_METHOD: Method?

    /** @see java.nio.MappedByteBufferAdapter */
    private val MAPPED_BYTE_BUFFER_ADAPTER_CLASS: Class<*>?

    /**
     * @see jdk.internal.misc.Unsafe
     * @see sun.misc.Unsafe
     */
    private val UNSAFE: Any?

    init {
        // Oracle JRE 6-8 / OpenJDK 6-8
        val sunDirectBuffer = classForNameOrNull("sun.nio.ch.DirectBuffer")
        DIRECT_BYTE_BUFFER_CLASS = classForNameOrNull("java.nio.DirectByteBuffer")

        CLEANER_METHOD = sunDirectBuffer?.reflectionMethodOrNull("cleaner")
            ?: DIRECT_BYTE_BUFFER_CLASS?.reflectionMethodOrNull("cleaner")
        CLEAN_METHOD = CLEANER_METHOD?.returnType?.reflectionMethodOrNull("clean")
            ?: classForNameOrNull("sun.misc.Cleaner")?.reflectionMethodOrNull("clean")

        // Strictly forbidden in Android since API level 28
        ATTACHMENT_METHOD = if (ANDROID_SDK_INT >= ANDROID_P) null else {
            sunDirectBuffer?.reflectionMethodOrNull("attachment")
            // They changed the name in Java 7 (???)
                ?: sunDirectBuffer?.reflectionMethodOrNull("viewedBuffer")
        }


        // Android API level 27, public API!
        // android.os.SharedMemory.unmap
        UNMAP_METHOD = if (ANDROID_SDK_INT < ANDROID_O_MR1) null else {
            classForNameOrNull("android.os.SharedMemory")
                ?.reflectionMethodOrNull("unmap", ByteBuffer::class.java)
        }

        // Android API, grey list
        // java.nio.NioUtils.freeDirectBuffer
        FREE_DIRECT_BUFFER_METHOD = classForNameOrNull("java.nio.NioUtils")
            ?.reflectionMethodOrNull("freeDirectBuffer", ByteBuffer::class.java)


        // Oracle JRE 9+ / OpenJDK 9+
        val unsafe = classForNameOrNull("sun.misc.Unsafe")
            // jdk.internal.misc.Unsafe doesn't yet have an invokeCleaner() method,
            // but that method should be added if sun.misc.Unsafe is removed.
            ?: classForNameOrNull("jdk.internal.misc.Unsafe")

        UNSAFE = try {
            unsafe?.getStaticField<Any?>("theUnsafe")
        } catch (_: Throwable) {
            null
        }
            ?: try {
                unsafe?.invokeStaticMethod("getUnsafe")
            } catch (_: Throwable) {
                null
            }

        UNSAFE_CLEAN_METHOD =
            unsafe?.reflectionMethodOrNull("invokeCleaner", ByteBuffer::class.java)


        // Android 4.1
        MAPPED_BYTE_BUFFER_ADAPTER_CLASS = classForNameOrNull("java.nio.MappedByteBufferAdapter")
    }

    fun releaseBuffer(buffer: Buffer?): ByteBuffer {
        if (buffer != null && buffer.isDirect) {
            val throwables = ArrayList<Throwable>()
            if (!releaseBuffer(buffer, throwables)) {
                LOGGER?.invoke(
                    "Can't release direct buffer: $buffer",
                    throwables.reduceOrNull { e, e2 ->
                        e.addSuppressed(e2)
                        e
                    },
                )

                try {
                    // Last chance: force garbage collection.
                    @Suppress("ExplicitGarbageCollectionCall")
                    System.gc()
                } catch (_: Throwable) {
                }
            }
        }
        return EMPTY_BYTE_BUFFER
    }

    private fun releaseBuffer(buffer: Buffer, throwables: ArrayList<Throwable>): Boolean {
        return try {
            @Suppress("DEPRECATION")
            java.security.AccessController.doPrivileged(
                PrivilegedExceptionAction {
                    releaseBuffer0(buffer, throwables)
                },
            )
        } catch (e: PrivilegedActionException) {
            throwables.add(e.cause ?: e)
            false
        } catch (e: Throwable) {
            throwables.add(e)
            releaseBuffer0(buffer, throwables)
        }
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "NestedBlockDepth", "LongMethod")
    private fun releaseBuffer0(buffer: Buffer, throwables: ArrayList<Throwable>): Boolean {
        try {
            // Android API level 27+, public API!
            // android.os.SharedMemory { public static void unmap (ByteBuffer buffer) }
            // https://android.googlesource.com/platform/frameworks/base/+/0f9429b/core/java/android/os/SharedMemory.java#235
            if (UNMAP_METHOD != null) {
                try {
                    // Static: the buffer is the argument, not the receiver.
                    UNMAP_METHOD.invoke(null, buffer)
                    return true
                } catch (e: Throwable) {
                    throwables.add(e)
                }
            }

            // Android API, grey list
            // java.nio.NioUtils { public static void freeDirectBuffer(ByteBuffer buffer) }
            // https://android.googlesource.com/platform/libcore/+/bacbadb/luni/src/main/java/java/nio/NioUtils.java#44
            if (FREE_DIRECT_BUFFER_METHOD != null) {
                try {
                    // Static, as above.
                    FREE_DIRECT_BUFFER_METHOD.invoke(null, buffer)
                    return true
                } catch (e: Throwable) {
                    throwables.add(e)
                }
            }

            // Oracle JRE 9+ / OpenJDK 9+
            if (UNSAFE_CLEAN_METHOD != null && UNSAFE != null) {
                try {
                    // >=JDK9 class sun.misc.Unsafe { void invokeCleaner(ByteBuffer buf) }
                    UNSAFE_CLEAN_METHOD.invoke(UNSAFE, buffer)
                    return true
                } catch (e: Throwable) {
                    throwables.add(e)
                }
            }

            // Android 4.1
            if (buffer.javaClass.simpleName == "MappedByteBufferAdapter") {
                try {
                    // ((java.nio.MappedByteBufferAdapter)buffer).free()
                    if (callBufferFree(buffer, MAPPED_BYTE_BUFFER_ADAPTER_CLASS)) {
                        return true
                    }
                } catch (e: Throwable) {
                    throwables.add(e)
                }
            }

            // Oracle JRE 6-8 / OpenJDK 6-8
            try {
                val cleaner: Any? = CLEANER_METHOD?.invoke(buffer)
                if (cleaner != null && CLEAN_METHOD != null) {
                    CLEAN_METHOD.invoke(cleaner)
                    return true
                }
            } catch (e: Throwable) {
                throwables.add(e)
            }

            // Alternate approach of getting the viewed buffer
            try {
                val viewedBuffer: Any? = ATTACHMENT_METHOD?.invoke(buffer)
                if (viewedBuffer != null && releaseBuffer(viewedBuffer as Buffer, throwables)) {
                    return true
                }
            } catch (e: Throwable) {
                throwables.add(e)
            }

            // Android 5.1.1
            // ((java.nio.DirectByteBuffer)buffer).free()
            // Apache Harmony
            // ((org.apache.harmony.nio.internal.DirectBuffer)buffer).free()
            try {
                // ((java.nio.MappedByteBufferAdapter)buffer).free()
                if (callBufferFree(buffer, DIRECT_BYTE_BUFFER_CLASS)) {
                    return true
                }
            } catch (e: Throwable) {
                throwables.add(e)
            }

            return false
        } catch (e: Throwable) {
            throwables.add(e)
        }

        return false
    }

    @Throws(Exception::class)
    private fun callBufferFree(buffer: Buffer, bufferClass: Class<*>?): Boolean {
        val freeMethod = buffer.reflectionMethodOrNull("free")
            ?: bufferClass?.reflectionMethodOrNull("free")
        if (freeMethod != null) {
            freeMethod.invoke(buffer)
            return true
        }
        return false
    }
}


/**
 * Proper cleanup for the [sun.nio.ch.DirectBuffer].
 *
 * @receiver Any [Buffer]
 *
 * @return the [empty ByteBuffer][EMPTY_BYTE_BUFFER]
 *
 * @see android.os.SharedMemory.unmap (Android API level 27+)
 * @see java.nio.NioUtils.freeDirectBuffer (Android API, grey list)
 * @see sun.misc.Unsafe.invokeCleaner (Oracle JRE 9+ / OpenJDK 9+)
 * @see java.nio.MappedByteBufferAdapter.free (Android 4.1)
 * @see org.apache.harmony.nio.internal.DirectBuffer.free (Apache Harmony)
 * @see sun.misc.Cleaner.clean (Oracle JRE 6-8 / OpenJDK 6-8)
 */
public fun Buffer?.releaseCompat(): ByteBuffer =
    BufferUtil0.releaseBuffer(this)


/**
 * Writes all [ByteBuffer.remaining] bytes of [buffer] to this channel.
 *
 * A write that accepts nothing fails instead of being retried: a blocking channel never does
 * that, so it means a non-blocking channel with no room, and retrying would spin a core
 * until the reader drains it, possibly forever.
 */
@Throws(java.io.IOException::class)
internal fun java.nio.channels.WritableByteChannel.writeFully(buffer: ByteBuffer) {
    while (buffer.hasRemaining()) {
        // JDK 8's `Channels.newChannel(OutputStream)` keeps accepting writes after close and
        // drops the bytes; JDK 9+ throws. Checked per write: a close can race the transfer.
        if (!isOpen) throw java.nio.channels.ClosedChannelException()
        if (write(buffer) == 0) {
            throw java.io.IOException(
                "Target channel accepted no bytes (${buffer.remaining()} left): " +
                    "transferTo needs a blocking channel",
            )
        }
    }
}

/**
 * Lets [read] fill at most [maxLength] bytes of this buffer by lowering its limit for the call.
 * The caller's limit is restored even if [read] throws: the buffer is the caller's, and a
 * shrunken limit would silently cap their next read or retry.
 */
internal inline fun ByteBuffer.readAtMost(maxLength: Long, read: (ByteBuffer) -> Int): Int {
    val limit = limit()
    val room = limit - position()
    if (room <= 0 || maxLength <= 0L) return 0
    if (room <= maxLength) return read(this)
    limitCompat(position() + maxLength.toInt())
    try {
        return read(this)
    } finally {
        limitCompat(limit)
    }
}

/** Adapt an array-only source without copying when the destination exposes its array. */
internal inline fun ByteBuffer.readViaArray(read: (ByteArray, Int, Int) -> Int): Int {
    val start = position()
    val length = remaining()
    if (hasArray()) {
        return read(array(), arrayOffset() + start, length).also {
            if (it > 0) positionCompat(start + it)
        }
    }
    val scratch = ByteArray(length)
    return read(scratch, 0, length).also { if (it > 0) put(scratch, 0, it) }
}
