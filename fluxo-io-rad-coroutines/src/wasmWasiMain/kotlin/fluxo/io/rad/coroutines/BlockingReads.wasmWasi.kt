package fluxo.io.rad.coroutines

import fluxo.io.rad.AsyncRandomAccessData
import fluxo.io.rad.RandomAccessData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** WASI preview 1 has one thread and no asynchronous file reads. */
@Suppress("InjectDispatcher") // This is the default that callers can replace.
internal actual val blockingReads: CoroutineDispatcher get() = Dispatchers.Default

internal actual suspend fun openFile(path: String): AsyncRandomAccessData =
    openOn(blockingReads) { RandomAccessData.open(path) }
