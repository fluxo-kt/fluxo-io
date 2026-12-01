package fluxo.io.rad

import java.io.File
import java.nio.file.Path

internal actual fun openLocalFile(file: File): RandomAccessData = openJvmFile(file)

internal actual fun openPlatformPath(path: Path): RandomAccessData = openNioPath(path)
