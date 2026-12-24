// Contains code adapted from Apache-2.0 projects: see NOTICE.

@file:Suppress("KDocUnresolvedReference")

package fluxo.io.rad

import androidx.annotation.RequiresApi
import fluxo.io.IOException
import fluxo.io.internal.Blocking
import fluxo.io.internal.InternalFluxoIoApi
import fluxo.io.internal.ThreadSafe
import fluxo.io.util.closeOnFailure
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

@ThreadSafe
@SubclassOptInRequired(InternalFluxoIoApi::class)
public actual interface RandomAccessData : Closeable, AutoCloseable {

    public actual val size: Long


    /**
     * Returns a new [InputStream] that can be used to read the underlying data.
     *
     * **The caller is responsible for closing the stream when it is finished!**
     *
     * @return a new input stream that can be used to read the underlying data.
     * @throws IOException if the stream can't be opened
     */
    @Throws(IOException::class)
    public fun asInputStream(): InputStream

    public actual fun slice(position: Long, length: Long): RandomAccessData

    public actual fun share(): RandomAccessData

    @Deprecated(
        "Use slice(position, length).share(): the same owned sub-range, made explicit.",
        ReplaceWith("slice(position, length).share()"),
        DeprecationLevel.ERROR,
    )
    public actual fun subsection(position: Long, length: Long): RandomAccessData


    @Blocking
    @Throws(IOException::class)
    public actual fun readAllBytes(): ByteArray

    @Blocking
    @Throws(IOException::class)
    public actual fun readFrom(position: Long, maxLength: Int): ByteArray


    @Blocking
    @Throws(IOException::class)
    public actual fun read(
        buffer: ByteArray,
        position: Long,
        offset: Int,
        maxLength: Int,
    ): Int

    @Blocking
    @Throws(IOException::class)
    public actual fun readFully(
        buffer: ByteArray,
        position: Long,
        offset: Int,
        maxLength: Int,
    ): Int

    /**
     * Reads a single byte of data.
     * The byte is returned as an integer in the range 0 to 255 (`0x00..0x0ff`).
     * This method blocks if no input is yet available.
     * Method behaves in the same way as the [InputStream.read] method.
     *
     * Note that this method can be highly inefficient for some implementations!
     * If multiple bytes are to be read, it is generally
     * more efficient to use [read] or [readFully].
     *
     * @param position the position from which data should be read
     *
     * @return the next byte of data as an integer
     *  or `-1` if the given position is greater than or equal to the data size,
     *  or if the file became shorter after it was opened and no longer has this byte.
     *
     * @throws IOException if the data can't be read
     * @throws IndexOutOfBoundsException if the [position] is invalid
     *
     * @see java.io.InputStream.read
     * @see java.io.RandomAccessFile.read
     */
    @Blocking
    @Throws(IOException::class)
    public fun readByteAt(position: Long): Int


    @Deprecated(
        "Suspends but blocks the calling thread for the whole read. Use asAsync(dispatcher), " +
            "e.g. rad.asAsync(Dispatchers.IO).read(…).",
        ReplaceWith(
            "asAsync(Dispatchers.IO).read(buffer, position, offset, maxLength)",
            "kotlinx.coroutines.Dispatchers",
        ),
        DeprecationLevel.ERROR,
    )
    @JvmSynthetic
    public actual suspend fun readAsync(
        buffer: ByteArray,
        position: Long,
        offset: Int,
        maxLength: Int,
    ): Int

    @Deprecated(
        "Suspends but blocks the calling thread for the whole read. Use asAsync(dispatcher), " +
            "e.g. rad.asAsync(Dispatchers.IO).read(…).",
        ReplaceWith(
            "asAsync(Dispatchers.IO).readFully(buffer, position, offset, maxLength)",
            "kotlinx.coroutines.Dispatchers",
        ),
        DeprecationLevel.ERROR,
    )
    @JvmSynthetic
    public actual suspend fun readFullyAsync(
        buffer: ByteArray,
        position: Long,
        offset: Int,
        maxLength: Int,
    ): Int


    /**
     * Reads a sequence of data bytes starting at the given [position].
     * If the given [position] is greater than the data size no bytes are read.
     *
     * @param buffer the buffer into which bytes are to be transferred
     * @param position the position from which data should be read
     *
     * @return number of bytes read
     *  or `-1` if the given position is greater than or equal to the data size.
     *
     * @throws IOException if the data can't be read
     * @throws IndexOutOfBoundsException if the [position] is invalid
     *
     * @see java.nio.channels.FileChannel.read
     * @see java.nio.channels.AsynchronousByteChannel.read
     */
    @Blocking
    @Throws(IOException::class)
    public fun read(buffer: ByteBuffer, position: Long): Int

    /**
     * Reads a sequence of data bytes starting at the given [position].
     * If the given [position] is greater than the data size no bytes are read.
     *
     * @param buffer the buffer into which bytes are to be transferred
     * @param position the position from which data should be read
     *
     * @return number of bytes read
     *  or `-1` if the given position is greater than or equal to the data size.
     *
     * @throws IOException if the data can't be read
     * @throws IndexOutOfBoundsException if the [position] is invalid
     *
     * @see java.nio.channels.AsynchronousFileChannel.read
     * @see java.nio.channels.AsynchronousByteChannel.read
     */
    @Deprecated(
        "Suspends but blocks the calling thread for the whole read. " +
            "Use withContext(Dispatchers.IO) { read(buffer, position) }.",
        // AsyncRandomAccessData has no ByteBuffer read: run the blocking one on an IO thread.
        ReplaceWith(
            "withContext(Dispatchers.IO) { read(buffer, position) }",
            "kotlinx.coroutines.Dispatchers",
            "kotlinx.coroutines.withContext",
        ),
        level = DeprecationLevel.ERROR,
    )
    @JvmSynthetic
    public suspend fun readAsync(buffer: ByteBuffer, position: Long): Int


    /**
     * Transfers all bytes to the given [WritableByteChannel].
     *
     * This method is potentially much more efficient than a simple loop that reads from this data
     * and writes to the target [channel]. Many operating systems can transfer bytes directly from
     * the filesystem cache to the target channel without actually copying them.
     *
     * @param channel the target channel
     * @param bufferSize size of the buffer to use, if applicable
     * @param directBuffer whether to use direct buffer, if applicable
     *
     * @returns The number of bytes, possibly zero, that were actually transferred.
     *
     * @throws NonWritableChannelException If the target [channel] was not opened for writing
     * @throws ClosedChannelException If either this data or the target [channel] is closed
     * @throws AsynchronousCloseException If another thread closes either channel while the
     *   transfer is in progress.
     * @throws ClosedByInterruptException If another thread interrupts the current thread while
     *  the transfer is in progress, thereby closing both and setting the current thread's
     *  interrupt status.
     * @throws IOException If some other I/O error occurs
     *
     * @see java.nio.channels.FileChannel.transferTo
     * @see java.io.InputStream.transferTo
     */
    @Blocking
    @Throws(IOException::class)
    public fun transferTo(
        channel: WritableByteChannel,
        bufferSize: Int = DEFAULT_BUFFER_SIZE,
        directBuffer: Boolean = true,
    ): Long

    /**
     * Transfers all bytes to the given [OutputStream].
     *
     * @param stream the target stream
     * @param bufferSize size of the buffer to use, if applicable
     *
     * @returns The number of bytes, possibly zero, that were actually transferred.
     *
     * @throws IOException If some other I/O error occurs
     *
     * @see kotlin.io.copyTo
     * @see java.io.InputStream.transferTo
     * @see java.io.InputStream.readNBytes
     * @see java.nio.channels.FileChannel.transferTo
     */
    @Blocking
    @Throws(IOException::class)
    public fun transferTo(stream: OutputStream, bufferSize: Int = DEFAULT_BUFFER_SIZE): Long


    /** Home of the `RandomAccessData.open(…)` factories (see the common declaration). */
    public actual companion object {
        private const val DEFAULT_BUFFER_SIZE = 128 * 1024

        /** Same as `open(File(path))`. */
        @Blocking
        @JvmStatic
        @Throws(IOException::class)
        public actual fun open(path: String): RandomAccessData = open(File(path))

        /**
         * Opens [file] for random-access reads. Returns a handle: close it once when finished.
         *
         * Android checks the opened descriptor and rejects named pipes without waiting for a
         * writer. Other JVMs check the path first, because Java has no open that does not wait:
         * if a named pipe replaces the file between the check and the open, the open waits for
         * a writer.
         *
         * Reads are positional `FileChannel` reads, safe to run from many threads at once.
         * Memory mapping is not the default: a mapped file truncated by another process
         * fails reads with an `InternalError` instead of an [IOException]. Use
         * `Rad.forByteBuffer(file)` to choose mmap explicitly.
         *
         * Interrupting a reading thread (`Future.cancel(true)`, `shutdownNow()`) fails only that
         * read. Every other handle, and later reads on this one, keep reading the same file.
         *
         * @throws IOException if the file cannot be opened or is not a regular file
         */
        @Blocking
        @JvmStatic
        @Throws(IOException::class)
        public fun open(file: File): RandomAccessData = openLocalFile(file)

        /**
         * Opens the file at [path], including paths from NIO providers such as zip or jimfs.
         * Android checks the acquired descriptor for absolute paths on its built-in Linux file
         * system that can be passed to the SDK without changing their filename bytes.
         * Returns a handle: close it once when finished.
         *
         * @throws IOException if the file cannot be opened or is not a regular file
         */
        @Blocking
        @JvmStatic
        @RequiresApi(26)
        @Throws(IOException::class)
        public fun open(path: Path): RandomAccessData = openPlatformPath(path)

        /**
         * Only a regular file has a fixed range that can be read at positions.
         */
        // internal, not private: the @JvmStatic open() overloads would otherwise need
        // synthetic accessors (Lint SyntheticAccessor).
        internal fun notRegular(file: Any) = IOException("Cannot open $file: not a regular file")

        /** Takes over [channel]: closed here if setup fails, else by the last handle. */
        internal fun openChannel(channel: FileChannel): RandomAccessData =
            channel.closeOnFailure { RadFileChannelAccessor(it) }
    }
}

internal expect fun openLocalFile(file: File): RandomAccessData

@RequiresApi(26)
internal expect fun openPlatformPath(path: Path): RandomAccessData

@RequiresApi(26)
internal fun openNioPath(path: Path): RandomAccessData {
    // One lookup distinguishes a known non-regular file from a path we cannot classify.
    // The provider's open reports missing or inaccessible paths using its own exceptions.
    val attributes = try {
        Files.readAttributes(path, BasicFileAttributes::class.java)
    } catch (_: IOException) {
        null
    }
    if (attributes?.isRegularFile == false) throw RandomAccessData.notRegular(path)
    return RandomAccessData.openChannel(FileChannel.open(path, StandardOpenOption.READ))
}

internal fun openJvmFile(file: File): RandomAccessData {
    // A JVM pathname precheck rejects ordinary FIFOs before FileInputStream can wait for a writer.
    // The path can still change before open. Let the open diagnose missing and inaccessible files.
    if (!file.isFile && file.exists()) throw RandomAccessData.notRegular(file)
    return FileInputStream(file).closeOnFailure { fileRad(it) }
}
