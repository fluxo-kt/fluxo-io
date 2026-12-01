package fluxo.io.rad

import java.io.File

internal actual fun openLocalFile(file: File): RandomAccessData = openJvmFile(file)
