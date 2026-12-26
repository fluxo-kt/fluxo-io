# Changelog [^1]


## Unreleased

[//]: # (Removed, Added, Changed, Fixed, Updated)


## [0.2.0] - 2026-12-26

Version 0.1.1 was tagged but never published to Maven Central; its changes ship here.

### Added

- `RandomAccessData.slice(position, length)`: a no-copy range view that needs no
  close (it cannot leak) and reads only while its handle is open.
- `RandomAccessData.share()`: another handle that keeps the data open on its
  own; close it once.
- New optional module `fluxo-io-rad-coroutines`: `AsyncRandomAccessData.open(path)` and
  `RandomAccessData.asAsync()`, for reads that suspend without blocking the caller. A cancelled
  read that has not started never runs; one that is running is waited for.
- `RandomAccessData.open(path)` on every target, reading real files with
  positional reads: `FileChannel` on JVM/Android (also `open(File)` and
  `open(Path)`, callable from Java), `pread` on Apple/Linux/Android Native,
  `ReadFile` on Windows, Node's `fs` on JS and Wasm-JS (Node, Bun, Deno), and
  `fd_pread` on Wasm-WASI. A browser has no file system: `open(path)` throws.
  On JVM and Native, only regular files open: a directory, FIFO or device throws.
- Android: `RandomAccessData.open(ParcelFileDescriptor)` and
  `open(AssetFileDescriptor)`. A pipe or socket is copied into memory once, up to
  8 MiB; more fails with `IOException`. For larger input, pass an app-private
  directory and a byte limit to copy into a temporary file instead, e.g.
  `open(pfd, context.cacheDir, maxBytes)`.
- `AsyncRandomAccessData.open(path)` on JS and Wasm-JS (Node's async `fs`: reads
  never block the event loop; the open is one quick synchronous call) and
  `AsyncRandomAccessData.open(Blob)` on JS (browser `Blob`/`File`).
- Wasm-WASI target.
- New modules: `fluxo-io-rad-okio` (`RandomAccessData.open(FileHandle)`,
  `RandomAccessData.asFileHandle()`, `RandomAccessData.source()`) and
  `fluxo-io-rad-kotlinx-io` (`RandomAccessData.open(Path)`, `RandomAccessData.asRawSource()`).
  Both are optional: the core never needs them.
- `RandomAccessData.asSeekableByteChannel()` on JVM and Android 7+ (`Rad.asSeekableByteChannel` from
  Java): a read-only channel over any source or slice, for libraries that take one, such as archive readers.
- `io.github.fluxo-kt:fluxo-io-bom`: keeps the core and its adapters on one version.
  Gradle applies it automatically; Maven users import it and depend on the `-jvm` artifacts,
  e.g. `fluxo-io-rad-jvm`.

### Changed

- **The license is now [MITNC 1.1](LICENSE) (MIT + No Capture), was Apache-2.0.** Everyone may
  use, change and sell the library except the AI labs that section 2(a) excludes.
  Version 0.1.0 stays under Apache-2.0.
- **A closed handle never reads**: every read of a closed `RandomAccessData`, or
  of a slice taken from it, throws `IOException`, even while another handle keeps
  the data open. Before, such reads succeeded until the last handle closed, and
  `ByteArray`-backed instances kept reading after `close()`.
- `readAsync`/`readFullyAsync` are deprecated (error level): they suspended but
  blocked the calling thread. Use `asAsync().read(...)` from `fluxo-io-rad-coroutines`.
- `subsection(position, length)` is deprecated (error level), replaced by
  `slice(position, length).share()`; it will be removed in the next release.
  Most callers that never closed their subsections want plain `slice(...)`.
- **Artifact coordinate renamed** to `io.github.fluxo-kt:fluxo-io-rad` (was
  `fluxo-io` / `fluxo-io-jvm` / platform klibs in 0.1.0). Migrate the
  dependency coord; the old artifacts are no longer published.
- Toolchain: built with Kotlin 2.5.0 at language 2.2, AGP 9, JVM target 8 (as in 0.1.0),
  Android minSdk 21. Consumers need Kotlin 2.1+ on the JVM and Kotlin 2.5+ on
  Native/JS/Wasm (a klib is readable only by its compiler's minor or newer).
- Each module publishes its Native, JS and Wasm code as one Kotlin archive (`.kar.xz`) instead of
  an artifact per target. Depend on the module itself (`fluxo-io-rad`): names such as
  `fluxo-io-rad-iosarm64` do not exist. Shared multiplatform code (`commonMain`) that uses the library also needs
  Kotlin 2.5+; an older Kotlin still builds its JVM and Android code.
- The core depends only on the Kotlin standard library, on every platform, and ships no ProGuard/R8 rule:
  shrunk Android apps need none.
- Publishing via Maven Central Portal (vanniktech); Sonatype S01/OSSRH retired.
- `Rad.forByteBuffer(buffer)` no longer frees the caller's buffer on close (using
  it afterwards could crash the JVM); pass `{ buffer.releaseCompat() }` in
  `resources` to keep that. Its data ends at the buffer's limit, not capacity.
- Implementing `RandomAccessData` outside this library now needs
  `@OptIn(InternalFluxoIoApi::class)` (an error; it was a warning that could not
  be silenced), and implementations must provide `slice` and `share`.

### Removed

- The coroutine functions for Java's asynchronous channels (`aRead`, `aWrite`, `aLock`, `aAccept`,
  `aConnect` in `fluxo.io.nio`). Cancelling one closed the channel for everyone using it. Read files with
  `AsyncRandomAccessData.open(path)` from `fluxo-io-rad-coroutines`; writes, locks and sockets are
  outside a read-only library.
- The `macosX64`, `tvosX64`, `watchosX64` and `watchosArm32` targets, which Kotlin 2.5 no longer
  builds. The Intel iOS simulator (`iosX64`) stays.

### Fixed

- A file factory given `size = -1` now throws `IndexOutOfBoundsException`, as any negative size
  does. It opened everything after the offset, so a wrong length calculation went unnoticed. Leave
  `size` out for the rest of the file.
- Reads and transfers no longer spin forever when the source returns 0 bytes, the
  file shrinks under `transferTo`, or a non-blocking target channel accepts nothing:
  they now throw `IOException` naming the cause.
- Interrupting a thread that reads a file (`Future.cancel(true)`, `shutdownNow()`) no
  longer closes the file for every other handle: only that read fails. Applies to files
  opened by `open(…)`, `Rad.forFileChannel(File)` and `Rad.forFileChannel(FileDescriptor)`;
  a `FileChannel` or stream passed in by the caller still closes.
- `Rad.forAsyncFileChannel` blocking reads no longer need `kotlinx-coroutines` at runtime: without
  that optional library they crashed with `NoClassDefFoundError`. Interrupting such a read fails
  only that read with `InterruptedIOException`; it closed the channel for every handle.
- `Rad.forByteBuffer(File)` closes the file once it is mapped. It held a descriptor until close,
  and a process can run out of them.
- Stream-factory sources read on when a stream returns 0 bytes from a bulk read but still answers
  its one-byte `read()`. A pooled stream that fails to close no longer fails a read that succeeded.
- `Rad.forAsyncFileChannel` blocking reads wrap a checked exception that is not an `IOException`
  in one: Java callers could not catch it.
- Android: releasing a direct buffer (`releaseCompat()`, or the buffer of a `transferTo`) failed on
  some versions, Android 11 among them, logged an error and forced a garbage collection each time.
- `readByteAt` returns `-1` on every source when the file became shorter after it was
  opened; file-channel, byte-channel and stream sources threw instead.
- Opening a file channel or `SeekableByteChannel` no longer fails when the file changes
  size at that moment: the size is read once.
- An exception thrown by the `setFluxoIoLogger` callback no longer replaces the result
  of the read that reported to it.
- Streams from `asInputStream()` check the `read` arguments as `InputStream` requires,
  even for an empty read.
- `transferTo` on implementations without a native `ByteBuffer` read (random-access
  file, stream factory) no longer allocates a temporary array per chunk.
- Read-after-(last-)close on direct/mmap `ByteBuffer` (was: JVM `SIGABRT`)
  and silent stream-handle leak in stream-factory sources. Reads on a freed
  shared resource now throw `IOException`; a close during a read defers the
  release until that read ends, and `close()` never waits for readers.
- `close()` is idempotent per handle: a `Closeable`-legal double close no
  longer frees the shared resource still used by other handles.
- Stream-factory sources: a slow user factory no longer blocks `close()`, and a
  stream opened while closing is no longer leaked.
- Stream, `DataInput` and byte-channel factory sources with a non-zero offset
  failed every read past `size - offset`.
- `Rad.forX(File)` factories leaked the opened file when the offset or size was
  invalid.
- `read(ByteBuffer, position)` left the caller's buffer limit lowered when the
  read threw.
- Slicing on an interrupted thread closed a `FileChannel` for every handle (each
  slice queried the file size); the size is now read once at open.
- Closing still closes the `resources` passed to a factory when releasing the
  main resource fails.
- Android: `Rad.forSeekableByteChannel` is marked `@RequiresApi(24)`; below API 24
  `SeekableByteChannel` does not exist, so calling it crashed.


## [0.1.0] - 2024-11-26

🌱 _Initial Maven Central release._


## Notes

[0.2.0]: https://github.com/fluxo-kt/fluxo-io/releases/tag/v0.2.0
[0.1.0]: https://github.com/fluxo-kt/fluxo-io/releases/tag/v0.1.0

[^1]: Uses [Common Changelog style](https://common-changelog.org/) [^2]
[^2]: https://github.com/vweevers/common-changelog#readme

