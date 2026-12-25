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

## Related benchmarks

- [giraone/java-io-benchmark-sample](https://github.com/giraone/java-io-benchmark-sample)
- [romromov/java-io-benchmark](https://github.com/romromov/java-io-benchmark)
- [Java tip: how to read files quickly](https://web.archive.org/web/20190810002722/http://nadeausoftware.com/articles/2008/02/java_tip_how_read_files_quickly)
