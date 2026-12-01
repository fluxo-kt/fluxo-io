package fluxo.io.rad

import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import fluxo.io.internal.IS_ANDROID
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.FileSystems
import java.nio.file.NoSuchFileException
import java.nio.file.Path

@RequiresApi(26)
internal actual fun openPlatformPath(path: Path): RandomAccessData {
    val name = path.androidPathname() ?: return openNioPath(path)
    return try {
        openAndroidPathname(name)
    } catch (e: ErrnoException) {
        throw e.asNioFailure(name)
    }
}

@RequiresApi(26)
private fun Path.androidPathname(): String? {
    // Let NIO resolve relative paths against its own default directory.
    if (!IS_ANDROID || !isAbsolute) return null
    val fs = fileSystem
    // A replacement default provider may translate names before opening them.
    if (fs !== FileSystems.getDefault() || fs.provider().javaClass.name !=
        "sun.nio.fs.LinuxFileSystemProvider"
    ) return null
    val name = toString()
    // The string rendering of a Unix path can replace malformed UTF-8 bytes.
    return name.takeIf { fs.getPath(it) == this }
}

@RequiresApi(26)
private fun ErrnoException.asNioFailure(name: String): IOException = when (errno) {
    OsConstants.ENOENT -> NoSuchFileException(name)
    OsConstants.EACCES -> AccessDeniedException(name)
    OsConstants.EEXIST -> FileAlreadyExistsException(name)
    else -> FileSystemException(name, null, message)
}.apply { initCause(this@asNioFailure) }
