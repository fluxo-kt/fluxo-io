package fluxo.io.rad

import fluxo.io.util.EMPTY_BYTE_ARRAY
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.fail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * A factory that opens the file itself must close it when setup fails: the caller never gets a
 * handle, so nothing else can. Each factory gets its own file, and the check asks whether this
 * process still holds THAT file open. A process-wide descriptor count is not usable: class
 * loading and other tests' cleanup move it, and the change lands on whichever factory ran.
 */
internal class RadFactoryFailureTest {

    @Rule
    @JvmField
    val temporary = TemporaryFolder()

    @Test
    fun fileFactoriesEnforceTheRequestedRange() {
        val bytes = byteArrayOf(91, 13, -1, 43)
        val file = temporary.newFile().also { it.writeBytes(bytes) }
        val empty = temporary.newFile()
        val end = bytes.size.toLong()
        for ((name, open) in FILE_FACTORIES) {
            // Every backend must support JVM buffer, scalar and async reads on an empty file.
            assertEmptyRad(open(empty, 0, null))
            for ((source, offset, length) in listOf(
                Triple(empty, 0L, 0),
                Triple(file, end, null), Triple(file, end, 0),
            )) {
                open(source, offset, length).use {
                    assertEquals(0L, it.size, name)
                    assertEquals(-1, it.read(ByteArray(1)), name)
                }
            }
            open(file, 1, null).use {
                assertContentEquals(byteArrayOf(13, -1, 43), it.readAllBytes(), name)
            }
            open(file, 1, 2).use {
                assertContentEquals(byteArrayOf(13, -1), it.readAllBytes(), name)
            }
            val invalidRanges =
                listOf(-1L to 0, 0L to -1, end to 1, end + 1 to null, 0L to 5, Long.MAX_VALUE to 1)
            for ((offset, length) in invalidRanges) {
                assertFailsWith<IndexOutOfBoundsException>("$name offset=$offset length=$length") {
                    open(file, offset, length).close()
                }
            }
        }
    }

    @Test
    fun fileFactoriesCloseTheFileWhenTheRangeIsInvalid() {
        val badOffset = 17L
        val files = mutableMapOf<String, File>()
        try {
            for ((name, open) in FILE_FACTORIES) {
                val file = File.createTempFile("rad-factory-$name", ".bin")
                files[name] = file
                file.writeBytes(ByteArray(16))
                val result = runCatching { open(file, badOffset, null) }
                result.onSuccess { it.use { fail("$name accepted an offset past EOF") } }
                assertIs<IndexOutOfBoundsException>(result.exceptionOrNull(), name)
            }
            val control = temporary.newFile()
            control.inputStream().use { _ ->
                val open = openFiles()
                assumeTrue("no way to list this process's open files", open != null)
                val observed = checkNotNull(open)
                assertContains(
                    observed, control.canonicalPath, "descriptor scan missed an open file",
                )
                val leaked = files.filterValues { file -> file.canonicalPath in observed }.keys
                assertEquals(emptySet(), leaked, "these factories leaked the file they opened")
            }
        } finally {
            files.values.forEach(File::delete)
        }
    }

    /** A mapping stays valid without its file, and a process can run out of descriptors. */
    @Test
    fun aMappedFileHoldsNoDescriptor() {
        val bytes = byteArrayOf(91, 13, -1, 43)
        val mapped = temporary.newFile().also { it.writeBytes(bytes) }
        val control = temporary.newFile().also { it.writeBytes(bytes) }
        RandomAccessData.open(control).use {
            RadByteBufferAccessor(mapped).use { rad ->
                val open = openFiles()
                assumeTrue("no way to list this process's open files", open != null)
                assertContains(checkNotNull(open), control.canonicalPath)
                assertFalse(mapped.canonicalPath in open, "the mapped file is still open")
                assertContentEquals(bytes, rad.readAllBytes())
            }
        }
    }

    /** Canonical paths of the files this process holds open; `null` when it cannot be listed. */
    private fun openFiles(): Set<String>? {
        val procFds = Paths.get("/proc/self/fd")
        return if (Files.isDirectory(procFds)) procFiles(procFds) else lsofFiles()
    }

    /** Linux: each fd is a link to its file. One can close between listing and read: skip it. */
    private fun procFiles(procFds: Path): Set<String> = Files.list(procFds).use { fds ->
        // Not fds.toList(): that resolves to Stream.toList(), JDK 16+, and the jdk8 lane runs this.
        fds.iterator().asSequence().mapNotNullTo(HashSet()) {
            runCatching { Files.readSymbolicLink(it).toString() }.getOrNull()
        }
    }

    /** macOS has no /proc: lsof prints `f<descriptor>`, then `n<canonical path>`, per file. */
    private fun lsofFiles(): Set<String>? = runCatching {
        // Not ProcessHandle (Java 9): tests compile for the Java 8 floor. The runtime name is
        // "<pid>@<host>" on HotSpot and OpenJ9.
        val pid = ManagementFactory.getRuntimeMXBean().name.substringBefore('@')
        val lsof = ProcessBuilder("lsof", "-p", pid, "-Fn").start()
        val names = lsof.inputStream.bufferedReader().readLines()
        check(lsof.waitFor() == 0 || names.isNotEmpty()) { "lsof failed" }
        // A mapped file is listed too, as `ftxt`: it has no descriptor.
        names.zipWithNext()
            .filter { (fd, name) -> name.startsWith('n') && fd != "ftxt" }
            .mapTo(HashSet()) { (_, name) -> name.substring(1) }
    }.getOrNull()
}

/** Memory-mapped files: one mapping holds at most `Int.MAX_VALUE` bytes and cannot be truncated. */
internal const val MAPPED_FILE = "ByteBuffer"

/** Every `Rad.forX(File, offset, size)` that opens the file; a `null` size means the rest. */
@Suppress("DEPRECATION")
internal val FILE_FACTORIES = mapOf<String, (File, Long, Int?) -> RandomAccessData>(
    "FileChannel" to { file, offset, size ->
        if (size == null) RadFileChannelAccessor(file, offset)
        else RadFileChannelAccessor(file, offset, size.toLong())
    },
    "SeekableByteChannel" to { file, offset, size ->
        if (size == null) RadSeekableByteChannelAccessor(file, offset)
        else RadSeekableByteChannelAccessor(file, offset, size.toLong())
    },
    "RandomAccessFile" to { file, offset, size ->
        if (size == null) RandomAccessFileRadAccessor(file, offset)
        else RandomAccessFileRadAccessor(file, offset, size.toLong())
    },
    MAPPED_FILE to { file, offset, size ->
        if (size == null) RadByteBufferAccessor(file, offset)
        else RadByteBufferAccessor(file, offset, size)
    },
    "AsyncFileChannel" to { file, offset, size ->
        if (size == null) RadAsyncFileChannelAccessor(file, offset)
        else RadAsyncFileChannelAccessor(file, offset, size.toLong())
    },
)

internal fun assertEmptyRad(empty: RandomAccessData) = empty.use {
    assertEquals(0L, empty.size)
    assertContentEquals(EMPTY_BYTE_ARRAY, empty.readAllBytes())
    assertContentEquals(EMPTY_BYTE_ARRAY, empty.readFrom(0))

    assertEquals(-1, empty.read(EMPTY_BYTE_ARRAY, 0))
    assertEquals(-1, empty.read(ByteArray(1), 0))
    assertEquals(-1, empty.read(EMPTY_BYTE_ARRAY, 1))
    assertEquals(-1, empty.read(ByteArray(1), 1))

    assertEquals(-1, empty.read(ByteBuffer.wrap(EMPTY_BYTE_ARRAY), 0))
    assertEquals(-1, empty.read(ByteBuffer.wrap(ByteArray(1)), 0))
    assertEquals(-1, empty.read(ByteBuffer.wrap(EMPTY_BYTE_ARRAY), 1))
    assertEquals(-1, empty.read(ByteBuffer.wrap(ByteArray(1)), 1))

    assertEquals(-1, empty.readByteAt(0))
    assertEquals(-1, empty.readByteAt(1L))

    assertFailsWith<IndexOutOfBoundsException> { empty.readFrom(1) }
    assertFailsWith<IndexOutOfBoundsException> { empty.readByteAt(-1L) }

    runBlocking {
        val async = empty.asAsync(Dispatchers.IO)
        assertEquals(-1, async.read(EMPTY_BYTE_ARRAY, 0))
        assertEquals(-1, async.read(ByteArray(1), 0))
        assertEquals(-1, async.read(EMPTY_BYTE_ARRAY, 1))
        assertEquals(-1, async.read(ByteArray(1), 1))
        assertEquals(-1, async.read(EMPTY_BYTE_ARRAY, 0, maxLength = 0))
        assertEquals(-1, async.readFully(ByteArray(1), 0))
    }
}
