# Benchmark results

[`2021-04.txt`](2021-04.txt) holds the raw tables of the benchmark this library's reader started from: three workloads on a Windows 10 PC (Java 8, SSD and HDD), a Redmi 3 Pro (Android API 21) and a Xiaomi POCO X3 (Android API 29), on internal memory and a flash drive. The `:benchmarks` module runs the same workloads today; [CONTRIBUTING.md](../../CONTRIBUTING.md#benchmarks) shows how.

**Treat the ranking below as a hint for what to measure, not as today's answer.** The code, runtimes and devices have changed since. Every run was single-threaded and read a file that was already in the page cache.

| Name in the tables | Factory in Kotlin | Java |
|---|---|---|
| `ByteArray` | `RadByteArrayAccessor` | `Rad.forArray` |
| `MappedByteBuffer` | `RadByteBufferAccessor` | `Rad.forByteBuffer` |
| `FileChannel` | `RadFileChannelAccessor` | `Rad.forFileChannel` |
| `SeekableByteChannel` (Android API 24) | `RadSeekableByteChannelAccessor` | `Rad.forSeekableByteChannel` |
| `InputStreamFactory` | `StreamFactoryRadAccessor` | `Rad.forStreamFactory` |
| `RandomAccessFile` | `RandomAccessFileRadAccessor` | `Rad.forRandomAccessFile` |
| `AsynchronousFileChannel` (Android API 26) | `RadAsyncFileChannelAccessor` | `Rad.forAsyncFileChannel` |

## Reading a whole file into memory

1. **Streams**: fast and dependable on every platform. For a single read, a plain `InputStream` does the same job.
2. **`FileChannel`**: dependable everywhere, but its speed varies a lot between platforms and drives.
3. **`RandomAccessFile`**: very good on Android; meant for one reader at a time.
4. **Mapping**: works everywhere, but one read rarely repays the cost of mapping, and the speed varies between platforms and drives.

## Copying to another file

Writing to a channel through a direct buffer almost always beats writing to a stream.

1. **`FileChannel`**, 128 KB or 64 KB buffer for streams: fast everywhere, and between channels it can avoid copying through memory.
2. **Mapping**, 128 KB or 64 KB for streams: very fast on Android, not so good on Windows.
3. **Streams**, 128 KB or 64 KB: dependable everywhere.
4. **`SeekableByteChannel`**, 128 KB or 64 KB: sometimes the fastest of all; readers wait for each other.
5. **`RandomAccessFile`**, 128 KB or 64 KB: speed varies a lot between platforms and drives; readers wait for each other.
6. **`AsynchronousFileChannel`**, 256 KB or 128 KB: do not use. It was the slowest and ran out of direct memory.

## Random reads

Ordered by throughput, 3,000 reads per run.

1. **`ByteArray`**, 32 KB or 64 KB buffer: 3 to 5 times faster than anything else.
2. **Mapping**, 64 KB or 128 KB: close to an array, above all on Android, and 2 to 3 times faster than the rest.
3. **`SeekableByteChannel`**, 128 KB or 64 KB: 5 to 150% faster than those below, but can be slower on Android; readers wait for each other.
4. **`FileChannel`**, 128 KB, 256 KB or 64 KB: 40 to 70% faster than those below, and dependable everywhere.
5. **Streams**, 256 KB or 128 KB: for sources that offer nothing better. They emulate random access with a pool of streams, and can win when reads are nearly in order.
6. **`RandomAccessFile`**, 256 KB or 128 KB: better avoided. 5 to 50% faster than streams, a little better on Android; readers wait for each other.
7. **`AsynchronousFileChannel`**, 256 KB or 128 KB: do not use, for the reasons above.

## Reads from coroutines

**Use `asAsync()` or `AsyncRandomAccessData.open(path)` from `fluxo-io-rad-coroutines`; the JDK's asynchronous file channel is no faster.** Reading through it (`aRead`, a function this library has since dropped) took 1.7 to 19 times as long as the trial adapter in five of six cases; in the sixth (64 readers, 1 MB) the two cannot be told apart.

The module reads through `withContext(Dispatchers.IO)`, the `withContext` column. The trial adapter, `asAsync(IO)` in the tables, had no coroutines dependency and so ran a cancelled caller's queued read anyway; proper cancellation costs no measurable time and about 50 to 130 more bytes per read.

Measured on a busy Mac (macOS 27, JDK 21, file in the page cache): 256 reads per operation, eight rounds, a fresh process per case, order shuffled each round. Not measured: Android, Linux, and Windows, whose asynchronous channel works differently. Raw rows: [`2026-12-suspending-reads.jsonl`](2026-12-suspending-reads.jsonl). "With a check" (`CHECKED`) is the trial adapter testing the caller's job itself.

Time against `asAsync(IO)` in the same round, below 1 is faster, with the 95% interval. "Again" is the same code run twice and shows the noise:

| Readers, size | `asAsync(IO)` median | on the caller | `asAsync(IO)` again | with a check | `withContext` | `aRead` |
|---|---|---|---|---|---|---|
| 1, 4 KB | 3.2 ms | 0.56 (0.29–1.1) | 0.90 (0.57–1.4) | 0.84 (0.50–1.4) | 1.1 (0.82–1.6) | 19 (8.8–39) |
| 1, 64 KB | 4.8 ms | 0.78 (0.59–1.0) | 1.1 (0.73–1.6) | 1.1 (0.87–1.3) | 1.00 (0.83–1.2) | 9.3 (6.4–14) |
| 1, 1 MB | 32.4 ms | 1.3 (0.76–2.2) | 1.0 (0.89–1.2) | 1.1 (0.92–1.3) | 1.2 (0.97–1.4) | 4.2 (3.0–5.8) |
| 64, 4 KB | 3.0 ms | 0.49 (0.31–0.77) | 0.89 (0.55–1.4) | 1.1 (0.62–1.9) | 1.4 (0.74–2.7) | 2.6 (1.3–4.9) |
| 64, 64 KB | 5.7 ms | 0.47 (0.34–0.65) | 0.99 (0.49–2.0) | 0.84 (0.59–1.2) | 0.83 (0.58–1.2) | 1.7 (1.2–2.4) |
| 64, 1 MB | 17.9 ms | 1.00 (0.71–1.4) | 0.93 (0.67–1.3) | 1.1 (0.85–1.4) | 1.1 (0.87–1.5) | 1.1 (0.71–1.6) |

Heap allocated per read (the readers' own buffers included), and direct memory still held at the end:

| Readers, size | on the caller | `asAsync(IO)` | with a check | `withContext` | `aRead` |
|---|---|---|---|---|---|
| 1, 4 KB | 118 B, 0.02 MB | 302 B, 0.08 MB | 287 B, 0.08 MB | 373 B, 0.08 MB | 348 B, 0.01 MB |
| 1, 64 KB | 359 B, 0.25 MB | 555 B, 1.25 MB | 553 B, 1.25 MB | 600 B, 1.25 MB | 580 B, 0.13 MB |
| 1, 1 MB | 4,223 B, 2.00 MB | 4,483 B, 18.00 MB | 4,489 B, 18.00 MB | 4,536 B, 18.00 MB | 4,453 B, 2.00 MB |
| 64, 4 KB | 1,230 B, 0.06 MB | 1,445 B, 0.17 MB | 1,448 B, 0.21 MB | 1,575 B, 0.19 MB | 1,496 B, 0.26 MB |
| 64, 64 KB | 16,575 B, 1.00 MB | 16,815 B, 3.00 MB | 16,828 B, 2.63 MB | 16,940 B, 3.06 MB | 16,877 B, 4.13 MB |
| 64, 1 MB | 262,374 B, 16.00 MB | 262,633 B, 49.00 MB | 262,618 B, 54.00 MB | 262,734 B, 54.00 MB | 262,671 B, 64.00 MB |

The JDK reads into an array through a direct buffer of the same size and keeps it for each thread that ever read, so large reads on a dispatcher with many threads hold much more memory than the reads need at one time. JDK 25 leaves these buffers out of its direct-memory counter: compare memory on JDK 21 or older.

## Related benchmarks

- [giraone/java-io-benchmark-sample](https://github.com/giraone/java-io-benchmark-sample)
- [romromov/java-io-benchmark](https://github.com/romromov/java-io-benchmark)
- [Java tip: how to read files quickly](https://web.archive.org/web/20190810002722/http://nadeausoftware.com/articles/2008/02/java_tip_how_read_files_quickly)
