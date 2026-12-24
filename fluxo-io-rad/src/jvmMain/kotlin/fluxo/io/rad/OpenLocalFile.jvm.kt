package fluxo.io.rad

import androidx.annotation.RequiresApi
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Path

internal actual fun openLocalFile(file: File): RandomAccessData = openJvmFile(file)

@RequiresApi(26)
internal actual fun openPlatformPath(path: Path): RandomAccessData {
    // An ordinary file opens like a File, whose reads survive an interrupted reader: a channel
    // from FileChannel.open owns its descriptor and takes it down with it. Other providers have
    // no File, and a name that is not valid text would change on the way through one.
    if (path.fileSystem === FileSystems.getDefault()) {
        val file = path.toFile()
        if (file.toPath() == path) return openJvmFile(file)
    }
    return openNioPath(path)
}
