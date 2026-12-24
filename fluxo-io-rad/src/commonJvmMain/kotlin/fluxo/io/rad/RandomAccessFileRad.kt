// Contains code adapted from Apache-2.0 projects: see NOTICE.

@file:Suppress("KDocUnresolvedReference")

package fluxo.io.rad

import fluxo.io.IOException
import fluxo.io.internal.AccessorAwareRad
import fluxo.io.internal.RadHandle
import fluxo.io.internal.SharedDataAccessor
import fluxo.io.rad.RandomAccessFileRad.RafAccess
import java.io.RandomAccessFile
import javax.annotation.concurrent.ThreadSafe

/**
 * [RandomAccessData] over a [RandomAccessFile] with one shared cursor across its views.
 *
 * @param access provides access to the underlying file
 * @param offset the offset of the section
 * @param size the length of the section
 *
 * @see org.springframework.boot.loader.data.RandomAccessDataFile
 */
@ThreadSafe
internal class RandomAccessFileRad
private constructor(access: RafAccess, offset: Long, size: Long, owner: RadHandle? = null) :
    AccessorAwareRad<RafAccess>(access, offset, size, owner) {

    constructor(raf: RandomAccessFile, offset: Long, size: Long, sourceSize: Long)
        : this(RafAccess(raf, sourceSize), offset, size)


    override fun view0(
        access: RafAccess, globalPosition: Long, length: Long, owner: RadHandle?,
    ) = RandomAccessFileRad(access, globalPosition, length, owner)


    override fun readByteAt0(position: Long): Int =
        access.readByte(offset + position)


    internal class RafAccess(
        private val api: RandomAccessFile,
        override val size: Long,
    ) : SharedDataAccessor(resources = arrayOf(api)) {

        private val monitor = Any()

        override fun read(bytes: ByteArray, position: Long, offset: Int, length: Int): Int =
            readAt(position) { api.read(bytes, offset, length) }

        @Throws(IOException::class)
        internal fun readByte(position: Long): Int = readAt(position) { api.read() }

        // The lease keeps the file open. The lock makes seek and read indivisible across handles.
        private inline fun readAt(position: Long, read: () -> Int): Int = withLease {
            synchronized(monitor) {
                api.seek(position)
                read()
            }
        }
    }
}
