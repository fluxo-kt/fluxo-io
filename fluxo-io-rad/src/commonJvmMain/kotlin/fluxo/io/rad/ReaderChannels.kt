package fluxo.io.rad

import java.io.FileDescriptor
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentLinkedQueue
import javax.annotation.concurrent.ThreadSafe

/** Where a read gets its channel. Every [acquire] is paired with one [release]. */
internal interface ReaderChannels {
    fun acquire(): FileChannel
    fun release(channel: FileChannel)
    fun close()
}

/**
 * Readers share the open file, never a channel: each read has a channel to itself, over the one
 * [descriptor]. The owner of [descriptor] must keep it open until after [close].
 *
 * Interrupting a thread closes the [FileChannel] it is reading. With a shared channel that ends
 * the data for every reader. It can also deadlock: the closing reader waits, holding the
 * channel's lock, for the other readers to leave, then takes its thread's interrupt lock, while
 * a second `Thread.interrupt()` holds that lock and wants the channel's (JDK and Android
 * `NativeThreadSet.signalAndWait`). A channel with one reader has nobody to harm or wait for.
 *
 * Every channel reads the file that was opened, even after its path was deleted or replaced.
 * Reopening by path could not promise that.
 */
@ThreadSafe
internal class ChannelPerReader(private val descriptor: FileDescriptor) : ReaderChannels {

    /** Grows to the largest number of reads that ever ran at once. */
    private val idle = ConcurrentLinkedQueue<FileChannel>()

    override fun acquire(): FileChannel = idle.poll() ?: BorrowingStream(descriptor).channel

    /** A channel closed by an interrupt is dropped; the next read makes another. */
    override fun release(channel: FileChannel) {
        if (channel.isOpen) idle.offer(channel)
    }

    override fun close() {
        while (true) (idle.poll() ?: return).close()
    }

    /** A closing channel closes the stream it came from, which would close the descriptor. */
    private class BorrowingStream(descriptor: FileDescriptor) : FileInputStream(descriptor) {
        override fun close() = Unit
    }
}

/** A channel the caller passed in and owns: there is no descriptor to make others from. */
internal class PassedChannel(private val channel: FileChannel) : ReaderChannels {
    override fun acquire(): FileChannel = channel
    override fun release(channel: FileChannel) = Unit
    override fun close() = Unit
}
