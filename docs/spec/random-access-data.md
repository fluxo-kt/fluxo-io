# Random-access data: behaviour contract

Every implementation of fluxo-io's random-access data, in Kotlin and in any future port (native TS/JS, Rust incl. WASM/WASI), must behave as stated here.
The executable form is `conformance-test/src/commonMain/kotlin/fluxo/io/rad/RadContract.kt`; a rule changes in both places together.

## Model

- **Data** is a read-only view over a fixed logical range `[0, size)`. The view does not freeze the backing bytes. Callers that need a consistent snapshot must supply stable backing.
- A **handle** is what a factory or `share()` returns. It holds one ownership of the underlying resource and must be closed once.
- A **slice** (`slice(position, length)`) is a view of a sub-range of a handle or of another slice. It copies nothing, owns nothing, and closing it does nothing. It reads only while the handle it came from is open.
- `share()` returns a new handle over the same range; it keeps the data readable after the original closes.

## Reads

Positions in a slice are relative to the slice. "Bounds error" means the platform's index/range error (Kotlin `IndexOutOfBoundsException`), raised before any byte is written.

| Operation | Result |
|---|---|
| `readFrom(position, maxLength)` | a new array of `min(maxLength, size - position)` bytes; empty when `position == size` or `maxLength == 0` |
| `read(buffer, position, offset, maxLength)` | `-1` when `position >= size` (checked first, even for an empty buffer); otherwise the count of bytes copied into `buffer` at `offset`: at most `n = min(maxLength, buffer.size - offset, size - position)` and at least 1 when `n > 0` (a source may cap one call, e.g. 64 KiB on Wasm), 0 only when `n == 0` |
| `readFully(...)` | same arguments and EOF rule as `read`. Otherwise returns exactly `n`, looping over short reads |
| `readAllBytes()` | the whole range |

- A negative position, a `position > size` for `readFrom`, a negative `maxLength`, or an `offset` outside `[0, buffer.size]` is a bounds error. Positions that do not fit 32 bits behave by their 64-bit value, never truncated.
- Bounds errors leave the buffer untouched. A successful read writes only the bytes it reports. If a later read fails during `readFully`, the buffer can already contain the prefix copied by earlier reads.
- A blocking read or transfer that still has work to do fails with an I/O error when it cannot make progress. An empty request is valid. In a stream adapter, a zero skip permits a discard read to establish progress or EOF, and a zero bulk read of a Java `InputStream` permits a one-byte read. A nonblocking channel can report temporary lack of readiness.

## Platform adapters

- Validate Java `InputStream.read` arguments before testing length or EOF. This adapter returns zero for a valid empty request. Its delegate uses the positional EOF rule above.
- On Android, `open(File)`, `open(String)`, and absolute `Path` values on the built-in Linux file system with a lossless string form verify the acquired descriptor. These opens reject a FIFO without waiting for a writer, even if the pathname changes. Relative paths, paths with filename bytes that do not round-trip through a string, and other providers keep their NIO route.
- NIO pathname admission rejects a known non-regular file from one attributes lookup. If the lookup cannot establish the file type, let the provider's open report the result.
- `FileChannel`, `SeekableByteChannel` and `RandomAccessFile` views derive and validate their ranges from one size observation on the held source. Later truncation can end reads inside that range: `read` and the JVM `readByteAt` then return `-1`, and an operation that promises every byte (`readFrom`, `readFully`, `readAllBytes`, a transfer) fails with an I/O error.
- Interrupting a JVM or Android thread fails only its own read. Every other handle of an opened file keeps reading that same file, even if its path was deleted or replaced. A `FileChannel` the caller passed in cannot be opened again, so an interrupt during a read ends it for every handle. Reads of a passed-in channel that is closed, by its owner or by an interrupt, fail with `ClosedChannelException`.
- Opening a path never waits for a named pipe's writer. On the JVM this holds only while the path does not change between the check and the open, because Java has no nonblocking open.
- The `RandomAccessFile` adapter owns the file cursor. It serializes each seek and read across all handles and returns the underlying EOF immediately.
- Stream factories validate a nonempty `ByteBuffer` destination before advancing a stream. A channel factory reads into that buffer directly. Array-only streams stage data only when the destination exposes no array.
- For a large forward gap, a file channel may seek within its stream. Verify the cursor movement and read the last skipped byte so a seek past physical EOF cannot count as a successful skip. Forward-only channels still discard bytes.
- An Android asset descriptor grants its declared range. Open regular files positionally on the granted descriptor. Pipes and sockets must have offset zero. Stop at a finite asset length and report early EOF. Unknown-length streams need actual EOF, so an input exactly at its budget needs one more read to distinguish EOF from overflow.
- Android stream opens use an 8 MiB byte limit for heap materialization by default. Callers may supply an app-private directory and a per-open disk limit. A spool is unlinked before copying and stays alive through its open handle. Check reliable descriptor errors at actual EOF, independently of platform stream-wrapper behavior. Copying is blocking and checks interruption between reads.

- A view for another I/O API (`InputStream`, `SeekableByteChannel`, Okio `Source`, kotlinx-io `RawSource`) does not own the data: closing it leaves the data open. The one exception is an Okio `FileHandle`, which takes ownership. Each view has its own position and follows its own API's rules for an empty read, the end of data and use after close.

## Slices

- `slice(position, length)` requires `0 <= position`, `0 <= length`, `position + length <= size`; otherwise a bounds error. `length` defaults to `size - position`.
- Slices nest; a slice of a slice is bounded by its parent slice.
- A slice of size 0 is valid and reads as empty data.

## Lifetime

- **A closed handle never reads, and neither does any slice taken from it**, even while another handle keeps the same data open. Every read, `slice()` and `share()` on it fails with an I/O error that tells the caller to use `share()` for an independent handle. Rationale: otherwise a read-after-close succeeds or fails depending on unrelated handles, which hides the caller's bug.
- Closing a handle twice is a no-op the second time. It must never give back a second ownership, which would free data other handles still use.
- Release the resource after the last handle closes and all in-flight accesses to it finish. Closing the last handle stops new accesses and returns without waiting for those already in flight.
- Report deferred cleanup failures, and failures to close a pooled stream after a read, through the diagnostic logger. A logger failure must leave the read result or its I/O error intact.

## Async

- Give an async read exclusive access to its destination until the call returns or throws, even after requesting cancellation.
- Opening for async reads must not block the caller either, and a caller cancelled during the open must leave nothing open.
- A cancelled read that has not started never runs. One that is running is waited for, so the destination is never written to after the call ends.
- An adapter over blocking reads owns the handle it wraps and moves each whole call, a `readFully` loop included, off the caller once.

## Fixture

Implementations are verified against generated data, never stored files: `byte(i) = (i * 31 + 7) mod 256` for `i` in `[0, 256)`. No byte equals its index and byte 0 is not 0, so a shifted read or an untouched zeroed buffer cannot pass.
