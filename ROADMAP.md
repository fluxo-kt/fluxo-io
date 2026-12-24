# Roadmap

Open work only, in the order to do it. Take the first task that nothing blocks. When a task is done, delete it and move
any lasting rule to its owner: [the contract](docs/spec/random-access-data.md), `AGENTS.md`, KDoc or `CHANGELOG.md`.

**Order: correct reads, then a release proven in a real app, then new capabilities, then speed.** Performance work before
0.2.0 is out of order, except where a task below needs a measurement to choose a fix.

## Release 0.2.0

One release uses the whole monthly Maven Central file budget, and the next two months then carry none
([`.github/AGENTS.md`](.github/AGENTS.md), Release publication). A defect found after the tag waits that long, so every
task here comes before the tag.

- [ ] **Tag and publish** (`RELEASING.md`), only when the maintainer says so. An app that needs 0.2.0 sooner uses an
  internal build from the local Maven repository (`./gradlew publishToMavenLocal`), which spends no Central budget. The upload is 73 publications and 1,616 files with signatures and
  checksums (44 MB), against a monthly threshold of about 1,167. Keep Sigstore bundles on the GitHub release unless Central needs them.
  - Maintainer decisions, with the count in hand: whether to spend one validation-only deployment
    (`automaticRelease = false`, dropped afterwards) to learn if Central accepts klib targets without their empty
    `-javadoc.jar` (up to 288 files fewer, still over the threshold; kotlinx and Ktor ship them); whether to ask Sonatype for a higher limit; whether any fluxo-kt artifact
    counts as commercial.

### Waiting for a fluxo-kmp-conf release newer than 0.23.1

Neither task blocks 0.2.0.

- [ ] **Pin the `published-state` action to that release**: delete `actions-up-ignore` from its `uses:` line in
  `.github/workflows/release.yml`, then run `actions-up`. The release tag must contain `.github/actions/published-state`.
- [ ] **Build on Kotlin 2.5.** With 0.23.1, `./updateBaseline` on Kotlin 2.5.0 fails to write verification metadata: the
  plugin asks for an Intel macOS compiler archive that Kotlin 2.5 does not publish. Kotlin 2.5 also drops
  `watchosArm32`; drop it and the deprecated x64 Apple targets (declared explicitly in each module) together, listed
  under Removed. Native, JS and Wasm consumers then need Kotlin 2.5, so never build a release on a Beta.

### Any time, blocking nothing

- [ ] **Move the Apple jobs to the `macos-26` runner** (`build.yml` and `release.yml`) before GitHub retires `macos-15`. Its default Xcode must be one the current
  Kotlin supports, and all four Apple shards must pass.
- [ ] **Clear the remaining npm alerts** (`minimatch`, `glob`, `serialize-javascript` in `.kotlin-js-store/yarn.lock`)
  when the Kotlin plugin ships a Mocha that allows the fixed versions. They reach only the test runner, never an
  artifact.

## After 0.2.0: ZIP entries as sources

An app that reads documents can drop its own archive code once a `RandomAccessData` can serve ZIP entries. This comes
after 0.2.0 by the maintainer's decision: no app waits for it, since apps can take internal builds.

- [ ] **Read entries from any bounded `RandomAccessData`.** Compare adapting an existing parser with owning one.
  Expose a stored, unencrypted entry as a slice. Keep decompression outside the core: JVM and Android have
  `java.util.zip.Inflater`; choose another target's implementation when a consumer needs it.
- [ ] **Reuse a nearby decoder for repeated reads of a compressed entry.** Candidates: decode forward, cache decoded
  blocks, cache the whole entry, keep decoder checkpoints. Compare bytes inflated, time to the first useful result and
  retained memory on real navigation.
- Cases both tasks must pass: ZIP64 directory offset, size and entry counts; the maximum-length archive comment; an
  empty, truncated or malformed archive (an error, never a seek before the start); truncated or trailing extra-field
  bytes; `..` in entry names; CRC mismatch; ZipCrypto and AES entries with a right, wrong and corrected password; a
  partial read that must not claim to have verified unread bytes; closing an entry without closing the archive.

## Then: choose the best source per device

`open()` keeps positional reads until a measurement on the target device beats them. Choose by what the source can do and
promise first, then by speed. File size alone never decides.

- [ ] **Build the unpublished `:benchmarks` module**: JMH through kotlinx-benchmark on the JVM, androidx.benchmark on
  devices. Workloads: full read, transfer to a file, and random reads, with 8 KiB to 256 KiB buffers. Vary only the axes
  that can change the decision: access pattern, read size, heap or direct destination, concurrency, cold or warm cache,
  runtime and device. Record time to first result, throughput, p50/p99, allocations, copies, syscalls, retained memory,
  and open and close cost.
- [ ] **Compare automatic choices for `open()`**: a bounded heap copy for small files (early close included), whole-file
  and windowed mapping for stable backing. A failed mapping must fall back to positional reads. A successful truncation
  test alone does not prove that backing is stable. Keep using a descriptor or buffer the caller already holds.
- [ ] **Compare Android `Os.pread` and `Os.sendfile` with `FileChannel`** on the same descriptor, for array and buffer
  destinations. [API 21 channels already call `pread`](https://android.googlesource.com/platform/libcore/+/android-5.0.2_r1/luni/src/main/java/java/nio/FileChannelImpl.java).
- [ ] **Evaluate a JDK 22+ layer** ([#16](https://github.com/fluxo-kt/fluxo-io/issues/16)): `FileChannel.map(…, Arena)` in
  `META-INF/versions/22` for mappings larger than `Int.MAX_VALUE` and explicit release, and `madvise` through the FFM
  `Linker` if a workload gains from it. Android's D8/R8, KMP on the JVM
  and plain Java on Maven and Gradle must all accept the jar. FFM does not exist on Android.

### Untested claims

Test one only when a task above depends on it.

| Claim | Evidence so far | Disproved if |
|---|---|---|
| Mapping speeds up small random reads on stable backing | [Two Android phones](docs/rust-random-access-io.md#two-android-phones-give-different-answers-to-the-same-comparison) gave different margins | No useful gain once page faults and retained memory count |
| A heap copy of a small file repays its startup | In-memory reads were cheapest per read | Open-to-close cost or memory exceeds positional reads |
| Mapped reads scale with threads | Lease design, unmeasured | Throughput is flat past 2 threads |
| `AsynchronousFileChannel` can pay for independent queued reads | Earlier runs were slow and ran out of direct memory | Blocking reads on a bounded dispatcher do as well |
| Virtual threads improve bounded offloading | JEP 444 describes carrier compensation | An ordinary worker dispatcher does as well |
| `MADV_RANDOM` as a default hurts | Lucene 10 made it the default, 10.3 reverted | Random-only workloads gain without hurting scans |
| File-to-file transfer can stay in the kernel | JDK-8292562 | A trace on the target shows a buffered copy |
| Buffered cursors remove frequent tiny reads | Single-byte file reads each reach the source | The consumer already buffers |
| Reusing a nearby decoder beats an index | Local movement is common in documents | Repeated distant jumps dominate |
| Batching separate ranges cuts syscalls or round trips | Ranges can merge or run in parallel | Over-reading or a delayed first result cancels the gain |
| Hints per operation beat one hint per open | A seek is often followed by a scan | Changed readahead slows the whole session |
| Windows reads serialize on one handle in Kotlin/Native | Offset reads complete synchronously | Callers have too few independent reads to notice |
| Pooled streams should keep recently read bytes | A pooled stream ahead of the request is skipped, never rewound | Buffering costs more than the replay it saves |

## Only when a consumer needs it

Anything with a dependency goes in its own module.

- **Export adapters:** Android `MediaDataSource` (API 23; reads after close return end of data), media3 `DataSource`
  (`:fluxo-io-rad-media3`), `StorageManager.openProxyFileDescriptor` (API 26).
- **Sources:** HTTP ranges (check 206 against 200, and `ETag`/`If-Range`); OPFS `FileSystemSyncAccessHandle` (dedicated
  workers only); browser `Blob` on Wasm-JS; Node async `FileHandle.read`; Bun `Bun.file().slice()`; Android
  `SharedMemory` (API 27) through the `ByteBuffer` source; several sources joined into one.
- **Open options:** storage budget, forced mechanism or access hints for `open()`, which otherwise stays argument-free.
- **Compressed assets:** a stream that can be reopened can replay; a one-shot provider descriptor needs a bounded copy.
- **One-shot streams:** `open()` for any `InputStream` (reading a regular file behind it in place, without a copy), and a copy that stays in memory while small and moves to the cache
  directory only when it grows, by bytes read, never by the length a provider reports. Today a call with a cache directory
  always writes a file, even for a few bytes. Catch: a wrong cache directory would then fail only on large input.
- **Stricter async adapter:** `asAsync` can start a queued read after cancellation. A stricter adapter keeps one dispatch
  per blocking call and leaves the destination untouched by others until the call returns.
- **Stream limits:** `maxPoolSize` caps idle streams. A cap on active streams makes callers wait or fail.
- **Transfers:** readiness-aware transfer into nonblocking channels; direct delivery to a device.
- **Memory:** borrowed windows separate from retained ones, since a small borrow can pin a large mapping; retained memory
  reported per source; a progressive cache for callers that can act before the final size is known.
- **OS features:** `madvise`, `posix_fadvise`, macOS `F_RDADVISE`/`F_NOCACHE`, Windows file mapping and
  `FILE_FLAG_RANDOM_ACCESS`, io_uring, Windows overlapped reads, JVM `ExtendedOpenOption.DIRECT` for one-pass scans.
- **Wasm size:** before adding a source to `open()` on Wasm, measure a `wasmJs` app using only `byteArrayRad` against one
  using `open()`. Every source `open()` can choose is linked into every app that calls it, and
  [wasmshake](https://github.com/sudo-kw/wasmshake) cannot shrink Kotlin's WasmGC output afterwards (read at `4941b31`).

## Ports to other languages

A port must pass the same cases as [the contract](docs/spec/random-access-data.md).

- Native TypeScript/JavaScript for Node, Bun, Deno and browsers.
- Rust, including WASM/WASI. See the [research report](docs/rust-random-access-io.md).

## Triggered modernization

- Kotlin's built-in ABI validation, once fluxo-kmp-conf supports this project's shape.
- Standard-library atomics, once the needed operations no longer require `ExperimentalAtomicApi`.
- Removing `Java8BufferCompat`, only as a deliberate source-API decision.
