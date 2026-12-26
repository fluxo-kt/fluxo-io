package fluxo.io.rad.coroutines

import fluxo.io.rad.AsyncRandomAccessData
import fluxo.io.rad.open as openNodeFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

@Suppress("InjectDispatcher") // This is the default that callers can replace.
internal actual val blockingReads: CoroutineDispatcher get() = Dispatchers.Default

/** Node reads files on its own threads, so nothing here needs a dispatcher. */
internal actual suspend fun openFile(path: String): AsyncRandomAccessData =
    AsyncRandomAccessData.openNodeFile(path)
