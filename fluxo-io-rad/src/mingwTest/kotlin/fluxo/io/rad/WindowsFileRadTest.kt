@file:OptIn(ExperimentalForeignApi::class)

package fluxo.io.rad

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.getenv
import platform.windows.CREATE_NEW
import platform.windows.CloseHandle
import platform.windows.CreateFileW
import platform.windows.DWORDVar
import platform.windows.DeleteFileW
import platform.windows.DeviceIoControl
import platform.windows.FILE_ATTRIBUTE_NORMAL
import platform.windows.FILE_BEGIN
import platform.windows.GENERIC_WRITE
import platform.windows.HANDLE
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.LARGE_INTEGER
import platform.windows.SetEndOfFile
import platform.windows.SetFilePointerEx
import platform.windows.WriteFile

/** What only the Windows file implementation can get wrong. */
internal class WindowsFileRadTest {

    /**
     * `ReadFile` takes the offset as two 32-bit halves. Everything past the first bytes reads as
     * zero, so an offset that lost its high half would read those first bytes instead.
     */
    @Test
    fun readsPastFourGigabytes() {
        val distant = 1L shl 32
        val path = checkNotNull(getenv("TEMP")).toKString() +
            "\\fluxo-rad-distant-" + Random.nextLong().toULong()
        try {
            createSparseFile(path, head = ByteArray(4) { 7 }, size = distant + 4)
            RandomAccessData.open(path).use {
                assertEquals(distant + 4, it.size)
                assertContentEquals(ByteArray(4), it.readFrom(distant))
                assertContentEquals(ByteArray(4) { 7 }, it.readFrom(0, 4))
            }
        } finally {
            DeleteFileW(path)
        }
    }

    /** Sparse, so the test needs no 4 GB of free disk. */
    private fun createSparseFile(path: String, head: ByteArray, size: Long) {
        val file = CreateFileW(
            path, GENERIC_WRITE.convert(), 0u, null,
            CREATE_NEW.convert(), FILE_ATTRIBUTE_NORMAL.convert(), null,
        )
        assertNotEquals(INVALID_HANDLE_VALUE, file, "cannot create $path")
        try {
            memScoped { writeSparse(checkNotNull(file), head, size, alloc<DWORDVar>()) }
        } finally {
            CloseHandle(file)
        }
    }

    private fun writeSparse(file: HANDLE, head: ByteArray, size: Long, count: DWORDVar) {
        val sparse = DeviceIoControl(file, FSCTL_SET_SPARSE, null, 0u, null, 0u, count.ptr, null)
        assertNotEquals(0, sparse, "cannot make the file sparse")
        val written = head.usePinned {
            WriteFile(file, it.addressOf(0), head.size.convert(), count.ptr, null)
        }
        assertNotEquals(0, written)
        val end = cValue<LARGE_INTEGER> { QuadPart = size }
        assertNotEquals(0, SetFilePointerEx(file, end, null, FILE_BEGIN.convert()))
        assertNotEquals(0, SetEndOfFile(file))
    }

    private companion object {
        /** From `winioctl.h`, which Kotlin/Native's Windows bindings leave out. */
        private const val FSCTL_SET_SPARSE = 0x900C4u
    }
}
