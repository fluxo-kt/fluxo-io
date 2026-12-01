# Random-access I/O in Rust

Share the byte-range contract where callers need the same bounds, lifetime, and consistency guarantees. Keep acquisition, delivery, and scheduling independent so callers can retain the paths their workload needs.

Fluxo's useful promise is that a caller can ask for bytes at a logical offset without knowing how the running device should deliver them. Rust already has good positional reads, bounded views, archive readers, and memory maps. The opportunity is to make them work together when the source, workload, or destination changes. For example, an EPUB reader can seek to the ZIP directory, seek to a chapter, then scan sequentially. The file supports random access throughout. Readahead, decompression, and the best way to deliver bytes can change between those three steps. [Fluxo behaviour contract](spec/random-access-data.md) · [Port and platform hypotheses](../ROADMAP.md#ports-to-other-languages)

## What the measurements establish

The Rust results below come from macOS on ARM64, using `positioned-io` 0.3.5, `zip` 9.8.1, and `object` 0.39.1. Measurements and source references date to 2026-12-01. The Android timings come from Reedy's device runs on 2021-04-09.

### Existing crates can read an EPUB inside another file

One container held 24 Reedy EPUB fixtures at nonzero offsets with unrelated bytes between books. The same ZIP parser opened each standalone book and read its embedded copy from a bounded region of an already-open file, a bounded region of RAM, and a direct byte slice. The first two views used `positioned_io::Slice` with `SizeCursor`, which supports seeking relative to the end of the book. All 268 ZIP entries matched by name and decompressed contents. The bounded sources returned EOF at the book boundary. Interleaving two cursors over one file region preserved their independent positions in the tested sequence. This is a working starting point for an Android-style subfile reader. [Bounded slice](https://docs.rs/positioned-io/0.3.5/positioned_io/struct.Slice.html) · [Size-aware cursor](https://docs.rs/positioned-io/0.3.5/positioned_io/struct.SizeCursor.html)

For seeking *inside* an entry, the compression method changed the result. Directory records are excluded from this table.

| Reedy fixture group | EPUBs | Stored files with a verified tail seek | Deflated files refused by the seek API |
|---|---:|---:|---:|
| EPUB conformance fixtures | 20 | 20 | 211 |
| Separate format-corpus fixtures | 4 | 4 | 30 |

Every stored file was the 20-byte `mimetype` marker. The Rust seek test compared each stored entry's tail with a sequential decode. An independent `zipinfo` inventory confirmed the methods and marker sizes. A zero-copy stored-entry benchmark on these books would exercise the marker and miss every chapter. The fixtures establish neither the mix of stored media in commercial books nor how frequently a reader jumps within a chapter. [ZIP seek API](https://docs.rs/zip/9.8.1/zip/read/struct.ZipArchive.html#method.by_index_seek)

Reedy already keeps decompression streams at known positions and resumes one near the next request. Compare that with streaming once, retaining a decoded chapter, or indexing decompressor checkpoints. Measure bytes inflated before the requested text appears, how much decoded data stays resident, and the cost of building any index. A forward-only reading session and repeated jumps back through the same long chapter can justify different choices. [zlib's indexed DEFLATE example](https://github.com/madler/zlib/blob/develop/examples/zran.c)

### The parser decides how much work reaches the storage layer

The query was “return section names and sizes” for two ARM64 Mach-O builds of ripgrep. Both on-demand paths used the same `object::ReadCache` over a counted file reader. One used the general object parser. The other walked the Mach-O header and segment load commands. All three paths produced the same section count and result hash for each binary.

| Input | Sections | Whole file into RAM | General parser on demand | Section-only parser on demand |
|---|---:|---:|---:|---:|
| Homebrew ripgrep | 17 | 6,589,088 B | 763,816 B | 2,264 B |
| Bundled ripgrep | 16 | 4,030,432 B | 4,272 B | 2,112 B |

The general parser loads symbol records during construction. Apple's `otool` reported 47,596 symbols in the Homebrew binary and 134 in the bundled one. Holding the file and I/O backend fixed, the section-only query reduced bytes read by **337×** and **2.02×**, respectively. When the job included all section bodies, the general on-demand reader consumed 5,140,314 B and 3,932,219 B. These counts measure bytes returned to the application. Disk traffic, elapsed time, and behaviour on malformed files were unmeasured. The section-only path also examines less metadata, which matters if the caller needs validation beyond the requested sections. [General Mach-O parser](https://docs.rs/object/0.39.1/src/object/read/macho/file.rs.html) · [ReadCache semantics and memory costs](https://docs.rs/object/0.39.1/object/read/struct.ReadCache.html)

A storage layer can preserve a parser's ability to ask for 2,264 bytes. Once the parser asks for 763,816, the backend has to supply them. Parquet's page index applies the same principle by letting a query skip pages before issuing reads. [Parquet page index](https://parquet.apache.org/docs/file-format/pageindex/)

The general reader remains useful when the caller needs symbols, broad format support, or the validation supplied by reading more metadata. The narrow reader changes that contract. A backend comparison that gives one parser credit for doing less validation or answering a smaller query compares different jobs.

### Two Android phones give different answers to the same comparison

Reedy's warmed, single-thread benchmark issued 3,000 random 1 KiB reads against a 7 MB file in internal storage. It mixed heap and direct destination buffers. Each row compares the same two implementations.

| Device | Mapped buffer | Positional `FileChannel` | Channel time / mapped time |
|---|---:|---:|---:|
| Redmi 3 Pro, Android API 21 | 28.615 ms | 51.664 ms | 1.81× |
| POCO X3, Android API 29 | 7.139 ms | 7.887 ms | 1.10× |

Treat these timings as a reason to vary device and destination buffer in a Rust study. They establish no Rust crossover size. The current JVM `open(File)` uses a positional channel, with mapping available explicitly. Linux server research also found that kernel synchronization could limit mmap throughput on the tested fast storage under multicore load. [Fluxo JVM open implementation](../fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/RandomAccessData.commonJvm.kt) · [USENIX FastMap study](https://www.usenix.org/conference/atc20/presentation/papagiannis)

## Useful crates and where they fit

| Need | Starting point | Design consequence |
|---|---|---|
| Read a bounded region at an offset | [positioned-io](https://docs.rs/positioned-io/0.3.5/positioned_io/) | Reuse its slices and independent cursors. Its 0.3.5 `RandomAccessFile` constructor issues `POSIX_FADV_RANDOM` on Linux. That advice disables file readahead, which can work against a long sequential scan after a seek. Keep the access hint a separate choice. [Constructor](https://docs.rs/positioned-io/0.3.5/src/positioned_io/raf.rs.html) · [Linux advice semantics](https://man7.org/linux/man-pages/man2/posix_fadvise.2.html) |
| Give a parser a stable memory window | [memmap2](https://docs.rs/memmap2/0.9.12/memmap2/struct.MmapOptions.html#method.map_if_safe) | A read-only descriptor can still refer to bytes another process changes or truncates. `map_if_safe` checks recognized immutability guarantees, including suitably sealed memory files and Linux/Android fs-verity. Owned immutable RAM is another source of stable slices. |
| Read archives from files or memory | [zip](https://docs.rs/zip/9.8.1/zip/read/struct.ZipArchive.html) · [rawzip](https://docs.rs/rawzip/latest/rawzip/) | Use ordinary seekable input for existing ZIP consumers. Compare rawzip's zero-copy slice path and file reader when the application controls the parser. Charge decompression and integrity checks to the workload that needs them. |
| Return a byte range that outlives the read call | [Tantivy FileSlice](https://docs.rs/tantivy/latest/tantivy/directory/struct.FileSlice.html) | Cheap logical slices and owned byte results suit immutable index files. Retaining a small view may keep its whole backing allocation or mapping alive. |
| Read object metadata or columnar data | [object ReadRef](https://docs.rs/object/0.39.1/object/read/trait.ReadRef.html) · [Parquet ChunkReader](https://docs.rs/parquet/latest/parquet/file/reader/trait.ChunkReader.html) | Implement the interface a parser already consumes. Parquet distinguishes a reader at an offset from an owned range and documents interactions between readers. `object::ReadCache` can retain overlapping reads separately to keep borrowed results valid. |
| Fetch disjoint ranges | [OpenDAL Reader](https://opendal.apache.org/docs/rust/opendal/struct.Reader.html#method.fetch) · [object_store](https://docs.rs/object_store/latest/object_store/trait.ObjectStore.html#method.get_ranges) | Submit known ranges together. OpenDAL can merge gaps, split chunks, and limit concurrency. A wrapper should forward the backend's specialized batch operation. |
| Perform async file reads | [Compio](https://docs.rs/compio/latest/compio/fs/struct.File.html) · [Tokio filesystem](https://docs.rs/tokio/latest/tokio/fs/) | Compio's completion-based interface can take ownership of an I/O buffer and return it with the result. A blocking pool can serve ordinary file operations behind an async interface. Compare cancellation, queueing, and per-call dispatch on the chosen runtime. |
| Search a contiguous byte window | [memchr](https://docs.rs/memchr/latest/memchr/) | Pass the window to the search routine. Its CPU dispatch can select a SIMD implementation without burdening the file API with instruction-set choices. |

## A candidate Rust interface

Keep one obvious opening operation, allow an already-open handle or memory slice as input, and retain explicit backend overrides. Resolve the backend once per open or batch where possible. A caller that already holds `&[u8]` should be able to pass it straight to its parser.

| What the caller wants | Operation to try | Cost or condition to expose |
|---|---|---|
| Fill an existing buffer | Positional `read_at(offset, dst)` plus an exact-read helper | Reuses the allocation. A memory source still copies bytes into the destination. |
| Inspect bytes in place | Borrow a contiguous window for a known lifetime | Avoids the copy. A stable backing is required, and a retained window can pin memory. |
| Decode or iterate sequentially | Independent `Read` cursor or buffered chunks | Works with existing decoders and early exit. A pipe needs replay or retained bytes to serve an earlier position. |
| Fetch several independent ranges | Optional batch operation | Specify result order and partial failures. Merging can save round trips, fetch unwanted bytes, or delay the first useful result. |
| Send bytes to a known destination | Optional range transfer between compatible endpoints | A kernel or device transfer may avoid a userspace copy. Checksumming, decryption, TLS, or a destination that requires CPU memory can change the route. |
| Read asynchronously | Adapter with an explicit execution and buffer-lifetime contract | Keep buffers and handles alive until in-flight work finishes, including when a caller drops its future. Keep blocking work off the caller's thread. |

Carry over Fluxo's checked nested slice bounds, 64-bit logical offsets, short-read handling, and independent ownership. Rust can encode a non-owning view with a borrow and independent ownership with a shared handle. Ordinary synchronous borrows can tie release to the end of the read without a per-read atomic lease. Detached operations still need ownership. Give the Kotlin and Rust read conventions distinct names where they differ. Fluxo's `readFully` clamps to both the source range and the remaining destination capacity. Rust's `read_exact` requires the entire destination and reports an error on premature EOF. A late I/O error can leave the destination changed. A Rust-facing adapter should also translate Kotlin's EOF sentinel to the result its caller expects. [Fluxo behaviour and lifetime rules](spec/random-access-data.md) · [Rust Read](https://doc.rust-lang.org/std/io/trait.Read.html#method.read_exact)

### Independent choices to keep open

| Decision | Alternatives | What changes the choice |
|---|---|---|
| How to acquire bytes | Borrow RAM, load the whole source, buffered scan, positioned read, whole-file map, windowed map, aligned direct I/O, remote ranges, decompression checkpoints, bounded temporary spool | Stability, seekability, working set, reuse, and setup cost before the caller closes |
| How to deliver them | Caller buffer, borrowed slice, owned shared bytes, short-lived window, reusable pool buffer, chunk iterator, independent cursor, scattered destination buffers, multi-range response, direct transfer | Destination, required lifetime, contiguity, and the cost of pinning the backing |
| How to schedule work | Synchronous read, buffered readahead, blocking pool, native completion, individual requests, merged ranges, bounded parallel reads, speculative prefetch, caller-supplied plan, shared work across readers | Dependencies between offsets, queue depth, tail latency, cancellation, and wasted work |
| Where to choose policy | Parser, format adapter, source constructor, handle, cursor, operation, batch planner, runtime, OS cache, offline profile supplying a default | Which layer knows the deciding fact, how often it changes, and what observing it costs |
| What to maintain | Existing crate, local helper, adapter, upstream improvement, conformance cases, read-trace tool, format-specific reader, portable core, optional platform backends, adaptive library | Code consumers can delete, specialized paths they retain, and the cost of proving behaviour on each target |

These choices compose. An index reader can borrow an immutable index, issue positioned reads for live payload files, and batch misses against a versioned remote object. A parser that learns its next offset from the bytes just read has a serial dependency. An index or speculation can change that dependency at a cost. On Linux, `preadv` reads from one starting file offset into several destination buffers. A list of unrelated file offsets requires a different operation. [Linux vectored reads](https://man7.org/linux/man-pages/man2/readv.2.html)

## Platform and source boundaries

- **Granted handles and shared cursors.** An Android asset descriptor can designate a subrange with its own start and length. A provider can return a pipe or socket. Keep the granted handle and respect its bounds. Reopening by path may lose both identity and access. On Windows, `seek_read` updates the file cursor, and Rust's `File::try_clone` shares the underlying handle. Independent logical cursors need to preserve their positions under interleaved reads. [Android asset descriptors](https://developer.android.com/reference/android/content/res/AssetFileDescriptor) · [Android providers](https://developer.android.com/reference/android/content/ContentResolver) · [Windows FileExt](https://doc.rust-lang.org/std/os/windows/fs/trait.FileExt.html) · [Rust file cloning](https://doc.rust-lang.org/std/fs/struct.File.html#method.try_clone)
- **Stable contents and partial failure.** Bounds checks protect offsets. A coherent snapshot also requires stable contents across reads. Offer live-file semantics when that is all a source can supply. A remote server may ignore `Range` and return the whole object. Check the returned range and pin a version or use a strong validator when combining responses. A failed operation or a replacement object must not silently turn a partial result into a different snapshot. [HTTP ranges and validators](https://www.rfc-editor.org/rfc/rfc9110.html#section-14)
- **Small logical reads can require large physical reads.** A mapped read can fault in a page, authenticated data can require an entire block, and DEFLATE may require earlier decoder state. A warm memory slice can require zero storage I/O. A 32-bit process can cover a larger logical file with 64-bit offsets and bounded windows. Direct-I/O alignment depends on the device and filesystem. [Linux direct I/O](https://man7.org/linux/man-pages/man2/open.2.html) · [zlib checkpoint design](https://github.com/madler/zlib/blob/develop/examples/zran.c)
- **The destination matters.** A CPU parser benefits from contiguous addressable bytes. An opaque file or socket transfer may bypass application memory. A supported storage-to-GPU transfer can avoid a trip through host RAM altogether. A public interface that requires a CPU buffer makes that extra trip mandatory. [NVIDIA GPUDirect Storage data paths](https://docs.nvidia.com/gpudirect-storage/overview-guide/functional-overview.html)
- **Fallbacks consume resources.** Turning a one-shot stream of unknown length into a seekable object requires replay or storage. Make memory and temporary-storage limits explicit. Report the unsupported operation if the remaining paths would exceed the budget or break the caller's consistency promise.

## How to decide whether to build the library

Define the physical limit for a particular result. Count the minimum bytes that must cross storage, network, CPU memory, and destination memory, the requests that must wait for one another, and the CPU work required to produce the result. The slowest of those constraints gives a lower bound. Include opening, probing, allocation, page faults, copying, cache pressure, and closing wherever the application pays for them.

Two sessions can have the same file and identical first read. One closes immediately. The other revisits a chapter a million times. Their best opening strategy can differ, and the information available at open is identical. A caller hint, a batch of future requests, or adaptation after observed reuse supplies information at different costs. Make the ordinary call usable without a hint, and charge any automatic selection overhead to its complete public path.

The format, request order, and API each set a different minimum. Authentication and decoder history set the minimum for a given representation. A genuinely dependent offset sets a minimum for serial requests until an index or speculation changes the available information. A required CPU buffer or constructor-wide readahead hint sets a cost through interface policy, which can be changed independently. Page faults and device transfer sizes belong to the selected backend and machine. A lower bound for one combination does not select a backend for another.

Start with an EPUB navigation trace and an independent sparse metadata or index reader. Two existing Rust workloads illustrate the range of requirements. Aponte's archive classifier reads a six-byte prefix. Its source-protection code has another Unix/Windows positional-read adapter with a different fallback. Either could benefit from removing duplicate platform plumbing. Its encrypted capture reader instead serves logical offsets out of authenticated 64 KiB pages and an in-memory tail. The format decides the minimum work for those reads.

1. Compare each consumer's best direct implementation with a composition of existing crates, then with the proposed shared interface. Check output equality, boundary handling, source consistency, cancellation, and release of resources.
2. Record access order, read sizes, reuse, and independent ranges. Include first open, early exit, sustained reading, and repeated jumps. Vary cache residency, file size relative to available RAM, concurrency, storage or provider type, and destination buffer.
3. Measure time to first useful result, throughput and tail latency, bytes read or decompressed, copies, allocations, syscalls, peak retained memory, and application code the shared path removes. Compare on Android, Windows, Linux, and Apple targets before assigning their defaults. For a WASM/WASI backend, verify the host's actual file capabilities and address-space limits.
4. If the same contract simplifies both readers and preserves their specialized paths within their performance and memory requirements, extract the portable core. If an adapter already delivers the result, ship the adapter. If format knowledge eliminates the dominant work, place that optimization in the format reader. The macOS byte counts and historical Android timings leave the end-user gain of an adaptive Rust library open.

**Local evidence locators.** The Reedy checkout holds the historical runs in `modules/Anizoptera/src/test/kotlin/azadev/io/rad/RandomAccessDataBenchmark.kt` (`benchmark_randomRead`), the stream pool in `Reedy/src/main/kotlin/azagroup/reedy/core/io/ZipWrapper.kt` (`requestInputStream`), and the books in `Reedy/src/test/resources/{epub,format-corpus}`. In Aponte, see `rust/crates/aponte-agent-preservation/src/{archive,source_protection}.rs` and `rust/crates/aponte-agent-engine/src/capture.rs`. For the two Mach-O inputs, the SHA-256 prefixes are `d7def79c57d0` (Homebrew) and `80a40205d7e4` (bundled).
