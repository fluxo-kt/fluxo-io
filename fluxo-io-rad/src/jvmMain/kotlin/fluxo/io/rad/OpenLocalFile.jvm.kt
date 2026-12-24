package fluxo.io.rad

import androidx.annotation.RequiresApi
import java.io.File
import java.nio.file.Path

internal actual fun openLocalFile(file: File): RandomAccessData = openJvmFile(file)

@RequiresApi(26)
internal actual fun openPlatformPath(path: Path): RandomAccessData = openNioPath(path)
