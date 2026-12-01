@file:JvmName("RadAndroid")

package fluxo.io.rad

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import fluxo.io.IOException
import fluxo.io.internal.Blocking
import fluxo.io.util.closeOnFailure
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import kotlin.math.min

private const val HEAP_LIMIT = 8L * 1024 * 1024
private const val UNKNOWN_LENGTH = -1L

/**
 * Opens [pfd] for random-access reads and takes ownership of it: closing the last handle closes
 * [pfd]. Returns a handle: close it once when finished.
 *
 * Regular files use positional reads. Pipes and sockets are copied into heap with an 8 MiB
 * limit. Use the cache-directory overload for larger inputs that require random access.
 *
 * @throws IOException if reading fails
 */
@Blocking
@Throws(IOException::class)
public fun RandomAccessData.Companion.open(pfd: ParcelFileDescriptor): RandomAccessData =
    openDescriptor(pfd, 0L, UNKNOWN_LENGTH, cacheDirectory = null, maxBytes = HEAP_LIMIT)

/**
 * Opens the range of [afd] (`startOffset`, `declaredLength`; an unknown length means to the
 * end of the file) and takes ownership of it: closing the last handle closes [afd]. Assets must
 * be stored uncompressed in the APK to have a descriptor at all.
 *
 * A pipe or socket must start at offset zero. Up to 8 MiB is copied into heap, stopping at
 * the declared length when known. Use the cache-directory overload for larger inputs.
 *
 * @throws IOException if reading fails
 */
@Blocking
@Throws(IOException::class)
public fun RandomAccessData.Companion.open(afd: AssetFileDescriptor): RandomAccessData =
    openDescriptor(afd.parcelFileDescriptor, afd.startOffset, afd.declaredLength, null, HEAP_LIMIT)

/**
 * Takes ownership of [pfd]. Copies pipes and sockets into an unlinked file in [cacheDirectory]
 * with a per-open [maxBytes] limit. Pass an existing app-private cache directory. Regular
 * files use the descriptor directly and are outside the copy limit.
 *
 * This call blocks during the copy. Interruption is checked between reads.
 * @throws IllegalArgumentException if [maxBytes] is negative, before ownership transfers
 * @throws IOException if the range cannot be opened within the budget
 */
@Blocking
@Throws(IOException::class)
public fun RandomAccessData.Companion.open(
    pfd: ParcelFileDescriptor, cacheDirectory: File, maxBytes: Long,
): RandomAccessData =
    openDescriptor(pfd, 0L, UNKNOWN_LENGTH, cacheDirectory, maxBytes)

/**
 * Takes ownership of [afd] and opens its declared asset range. Copies pipes and sockets into
 * an unlinked file in [cacheDirectory] with a per-open [maxBytes] limit. Pass an existing
 * app-private cache directory. A pipe or socket must start at offset zero. Regular files
 * use the descriptor directly and are outside the copy limit.
 *
 * This call blocks during the copy. Interruption is checked between reads.
 * @throws IllegalArgumentException if [maxBytes] is negative, before ownership transfers
 * @throws IOException if the range cannot be opened within the budget
 */
@Blocking
@Throws(IOException::class)
public fun RandomAccessData.Companion.open(
    afd: AssetFileDescriptor, cacheDirectory: File, maxBytes: Long,
): RandomAccessData =
    openDescriptor(afd.parcelFileDescriptor, afd.startOffset, afd.declaredLength, cacheDirectory, maxBytes)

private fun openDescriptor(
    pfd: ParcelFileDescriptor, offset: Long, length: Long, cacheDirectory: File?, maxBytes: Long,
): RandomAccessData {
    require(maxBytes >= 0L) { "maxBytes must be nonnegative: $maxBytes" }
    val input = pfd.closeOnFailure {
        val stat = try {
            Os.fstat(pfd.fileDescriptor)
        } catch (e: ErrnoException) {
            throw IOException("Cannot inspect the Android descriptor", e)
        }
        // The raw descriptor stream preserves absolute file positions and owns the PFD.
        // An asset stream's channel can report a range-relative size on newer Android.
        if (OsConstants.S_ISREG(stat.st_mode)) {
            val size = if (length == UNKNOWN_LENGTH) stat.st_size - offset else length
            if (offset < 0 || offset > stat.st_size || size < 0 || size > stat.st_size - offset) {
                throw IOException("Invalid asset range: offset=$offset, length=$length, size=${stat.st_size}")
            }
            val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            return FileChannelRad(stream.channel, offset, size, arrayOf(stream), stat.st_size)
        }
        if (!OsConstants.S_ISFIFO(stat.st_mode) && !OsConstants.S_ISSOCK(stat.st_mode)) {
            throw IOException("Expected a regular file, pipe or socket")
        }
        if (offset != 0L || length < UNKNOWN_LENGTH) {
            throw IOException("Unsupported stream asset range: offset=$offset, length=$length")
        }
        if (length > maxBytes) throw copyLimit(maxBytes)
        ParcelFileDescriptor.AutoCloseInputStream(pfd)
    }

    if (cacheDirectory == null) {
        return input.use {
            val bytes = HeapCopy(min(maxBytes, DEFAULT_BUFFER_SIZE.toLong()).toInt())
            copyRange(it, bytes, length, maxBytes)
            bytes.asRad()
        }
    }

    val file = input.closeOnFailure { openUnlinkedSpool(cacheDirectory) }
    return file.closeOnFailure {
        val channel = it.channel
        val size = input.use { source -> copyRange(source, Channels.newOutputStream(channel), length, maxBytes) }
        FileChannelRad(channel, 0L, size, arrayOf(file), size)
    }
}

private class HeapCopy(capacity: Int) : ByteArrayOutputStream(capacity) {
    // The accumulator is retired here. Its backing array can serve the range without a copy.
    fun asRad(): RandomAccessData = RadByteArrayAccessor(buf, 0, count)
}

private fun openUnlinkedSpool(directory: File): RandomAccessFile {
    val path = File.createTempFile("fluxo-io-", ".tmp", directory)
    return try {
        RandomAccessFile(path, "rw").closeOnFailure {
            // Android keeps an open inode usable after unlink. No path survives cancellation
            // or process death once the copy starts.
            if (!path.delete()) throw IOException("Cannot unlink the spool file")
            it
        }
    } catch (e: Throwable) {
        if (!path.delete() && path.exists()) e.addSuppressed(IOException("Cannot remove the spool file"))
        throw e
    }
}

private fun copyRange(input: InputStream, output: OutputStream, length: Long, maxBytes: Long): Long {
    val target = if (length == UNKNOWN_LENGTH) maxBytes else length
    val scratch = ByteArray(min(target, DEFAULT_BUFFER_SIZE.toLong()).toInt())
    var copied = 0L
    while (copied < target) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Descriptor copy interrupted")
        val count = input.read(scratch, 0, min(scratch.size.toLong(), target - copied).toInt())
        if (count < 0) {
            if (length != UNKNOWN_LENGTH) throw EOFException("Asset ended after $copied of $length bytes")
            return copied
        }
        if (count == 0) throw IOException("Descriptor copy made no progress")
        output.write(scratch, 0, count)
        copied += count
    }
    // A finite asset ends at its declared range, even if its producer keeps writing.
    // An unknown-length stream needs one EOF check to distinguish exact fit from overflow.
    if (length == UNKNOWN_LENGTH) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Descriptor copy interrupted")
        if (input.read() != -1) throw copyLimit(maxBytes)
    }
    return copied
}

private fun copyLimit(maxBytes: Long): IOException =
    IOException(
        "Descriptor exceeds the $maxBytes-byte copy limit. " +
            "Supply a larger app-private cache budget or read sequentially.",
    )
