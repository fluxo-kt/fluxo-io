# Roadmap, ideas, and notes

### Ports to other languages

The contract in [`docs/spec/random-access-data.md`](docs/spec/random-access-data.md)
is written so that ports can pass the same case table.

* Native TypeScript/JavaScript, across runtimes (Node, Bun, Deno, browsers).
* Rust, including Rust compiled to WASM/WASI. See the [Rust random-access I/O research report](docs/rust-random-access-io.md).

## Plan

- [ ] **Replay handle interruption while a sibling is reading.** Extend the existing independent-handles work. Use scripted read completion, interrupt and close order to check that one handle's interruption cannot invalidate another still-usable handle or publish a short read as complete. Put the seam beneath the production ownership logic. Keep real FileChannel tests for the platform rule that interruption can close the shared channel. A deterministic adapter that does not model that rule cannot expose the original case. Source: [Deterministic Simulation Testing](https://martinfowler.com/articles/deterministic-simulation-testing.html). Vault: `06-topics/programming/Replay fault interleavings by controlling when effects become visible.md`.

The first Android reader must be able to replace its random-access, source
factory and ZIP plumbing with Fluxo. Keep the implementation Kotlin-first.
Evaluate Android SDK calls and JVM FFM at the platform boundary when they
solve a caller problem. The [Rust study](docs/rust-random-access-io.md) informs
these choices. Java 8, Android API 21, the existing KMP targets and published
consumer compatibility still apply.

Work in this order: correct contracts and bound resource use, migrate the
reader paths those fixes unblock, then measure specific performance choices.
Native experiments, broader adapters and publication work have their own
triggers. None is a prerequisite for fixing the current read paths.

## Correctness first

| Task | Failure and completion condition |
|---|---|
| [x] Validate stream-pool capacity | Reject a negative limit before creating a stream. Zero disables pooling. |
| [x] Recover progress after zero skip | A bounded discard read establishes progress or EOF. Reuse one scratch buffer per discard. |
| [x] Define blocking channel readiness | A positive read that returns zero fails at the adapter. A readiness-aware API remains conditional on a caller that can resume it. |
| [x] Remove stream cleanup from the pool lock | Restore the idle bound before closing the evicted stream. A concurrent read proceeds while that close is stalled. |
| [x] Document the idle-stream limit | The cap bounds retained idle streams. Add active-stream admission only if a caller needs a total cap and can tolerate waiting or rejection. |
| [x] Honor Android streaming asset ranges | A finite pipe or socket returns only its declared bytes, even while the producer remains open. Early EOF and unsupported nonzero offsets fail. |
| [x] Bound Android materialization | Default to an 8 MiB heap copy limit. An explicit app-private spool has a per-open byte limit and is unlinked before copying. Forward-only callers can keep the provider stream. |
| [x] Classify the held Android descriptor | Use `fstat` on the held descriptor. Regular files stay positional. At actual EOF, use reliable peer status even on runtimes whose stream wrapper omits it. |
| [x] Enforce Java stream argument rules | Invalid ranges throw before I/O, including at EOF. Valid empty reads return zero. RAD keeps its separate positional EOF rule. |
| [ ] Evaluate stricter async offloading and queued cancellation | `asAsync` requires an offloading dispatcher from the caller. A queued read can start after cancellation. Any stricter adapter must preserve one dispatch per blocking operation and keep the destination exclusive until the call returns or throws. Test queued, running and cancelled work separately from handle closure. |
| [ ] Preserve independent handles under interrupt | Interrupting a positional `FileChannel` read can close the channel used by other handles. Keep serialized `RandomAccessFile` as a viable JVM option. Compare Android `Os.pread` against the real cancellation and descriptor-lifetime contract before changing defaults. |
| [x] Validate Android local-file opens | `File`, `String` and losslessly representable absolute paths on Android's built-in Linux provider use `O_NONBLOCK` and classify the held descriptor. Regular files keep positional reads, and a FIFO cannot make the open wait for a writer. |
| [ ] Validate JVM and remaining NIO opens | Their pathname prechecks can race replacement before open. Preserve Java 8, FIFO rejection and NIO provider semantics. |

## Reader migration

### M4. ZIP entries as sources

- [ ] Adapt the reader's existing Zip4j and `java.util.zip` routes to a bounded
  `RandomAccessData` source. Compare adapting an existing parser with owning
  one. Preserve entry identity, range, integrity and the encrypted-entry path.
- [ ] Expose stored payloads as slices where the archive contract permits.
  Check ZIP64 ranges, malformed metadata, CRC handling and encrypted entries
  before exposing raw bytes as decoded contents.
- [ ] Reuse a nearby decoder for DEFLATE. Keep forward decode, decoded-block
  caching, whole-chapter caching and decoder checkpoints as workload candidates.
  Compare inflated bytes, first useful result and retained memory on real
  navigation. The stored entries in the study were only mimetype markers.
- [ ] Keep inflation dependencies outside the core. JVM and Android can use
  `java.util.zip.Inflater`. Pick another target's implementation when a consumer
  needs it and preserve the same integrity contract.

### M5. Android reader migration

- [ ] Replace the reader's in-house random-access and source factories with
  `RandomAccessData.open(…)`. Keep charset transcoding and parser-specific code
  in the consumer. Verify descriptor ownership after migration.
- [ ] Replace archive I/O after M4 covers the reader's real ZIP routes. Check
  whether its byte-at-a-time consumers already buffer. If they do not, compare a
  buffered cursor with the existing stream adapter. Preserve mark/reset, skip,
  closure and bulk-read semantics. Count reads and allocations on the caller path.

## Backend choices

### M0. Measure only decisions that remain open

Use one unpublished `:benchmarks` module for performance work. Use JMH through
kotlinx-benchmark on JVM, its native harness if an existing KMP target needs a
result, and androidx.benchmark on Android devices. Record workload, device,
OS/API level, runtime, filesystem, date and the decision each result can change.

Vary the axes that can change the decision. Include values on both sides of
the relevant mechanism boundaries.

| Axis | Values |
|---|---|
| Source | Current public route, best direct rival and candidate with the same guarantees |
| Read size and destination | Tiny reads through bulk reads, heap vs direct vs opaque sink |
| Access pattern | First open and early exit, sustained sequential, random, strided, whole-file and repeated jumps |
| Concurrency | One reader through saturation, varied separately from queue depth |
| File size and residency | Cold and warm cache, working set below and above available RAM |
| Runtime | Supported JVM and Android runtimes and devices where the choice applies. Include an existing KMP target only when the change reaches it. |

Count time to first useful result, throughput, p50/p99, requested and decoded
bytes, copies, allocations, syscalls, resident and page-cache memory, open and
release cost. Sample around mechanism breakpoints. Expand where a result could
still change the decision.

Every shipped M1 default must cite results for its public route on the target
it changes. No full matrix is required to repair a correctness defect.

### M1. `open()` chooses the source

Keep positional channels as the baseline. Select by capability and promise
before comparing speed. Size-only thresholds are retired as a default design.

- [ ] Preserve eligible held handles and existing byte buffers. Avoid reopening
  paths or staging bytes where the caller already supplies the right source.
- [ ] Compare held-object validation with the remaining pathname prechecks
  while preserving FIFO and provider behavior. Android's SDK route already
  reads type and size from the acquired descriptor.
- [ ] Compare bounded heap copy with positional reads on small finite sources.
  Charge startup and retained memory, including callers that close early.
- [ ] Evaluate whole-range mapping and windowed mapping for stable backing.
  A successful truncate test alone cannot establish backing stability. Keep
  live or unknown backing on positional reads. Characterize failure on supported
  runtimes before offering broader mapping behavior.
- [ ] Keep ordinary open simple and explicit overrides available. Consider
  `OpenOptions` for storage budgets, mode overrides or workload hints only where
  a caller needs them. A seek followed by a scan can defeat an open-wide hint.
- [ ] Route pipes, sockets and compressed assets through bounded streaming,
  spool or replay according to capability and demand. A retained replay factory
  and a one-shot provider descriptor require different fallbacks.

### M2. Android `Os.pread` source (API 21)

- [ ] Compare Android's public `Os.pread` array and buffer paths with positional
  `FileChannel` on the same descriptor and range. [API 21 already called
  pread](https://android.googlesource.com/platform/libcore/+/android-5.0.2_r1/luni/src/main/java/java/nio/FileChannelImpl.java).
  Check buffer staging, allocations, concurrency and interrupt isolation.
  Use the descriptor classification task for `fstat` and any `lseek` probe.
  Keep the channel path where it serves the caller better.
- [ ] Evaluate SDK `Os.sendfile` for an eligible descriptor sink. Preserve range
  bounds, partial progress, ownership and fallback without duplicating output.
  Generic, transforming and nonblocking sinks have different contracts.

### M3. JDK 22+ layer in a multi-release jar

Candidate for a Kotlin JVM caller that needs larger mappings or explicit release.
Compare a `META-INF/versions/22` layer using `FileChannel.map(…, Arena)` with
windowed `ByteBuffer` maps and positional reads.

* Test slices across window boundaries and a single large mapping. A JVM
  `ByteBuffer` window is capped at `Int.MAX_VALUE` bytes.
* Compare `Arena` release with current cleaner behavior when explicit cleanup
  is unavailable. Preserve leases and require stable backing on both routes.
* Evaluate `madvise` through the FFM `Linker` only if a workload benefits.

Must keep working in every consumer kind: Android (check that D8/R8 ignore or
accept `META-INF/versions/22`), KMP JVM, plain Java on Maven and Gradle. FFM does
not exist on Android. Android retains its measured SDK or channel path.

### M6. Optional export adapters

| Adapter | Where | Why |
|---|---|---|
| `MediaDataSource` (API 23) | core Android: SDK only, no dependency | MediaPlayer and MediaExtractor |
| media3 `DataSource` | new module `:fluxo-io-rad-media3` | ExoPlayer integration |
| `StorageManager.openProxyFileDescriptor` (API 26) | core Android | any source as a seekable descriptor for APIs that only take one |

## Hypotheses to test when a caller decision depends on them

| # | Claim | Evidence so far | Overturned if |
|---|---|---|---|
| H1 | Mapping improves small random reads on stable backing | [Historical Android comparisons](docs/rust-random-access-io.md#two-android-phones-give-different-answers-to-the-same-comparison) found different margins over positional channels on two devices | Eligible targets show no useful gain once faults and retention count |
| H2 | A bounded heap copy repays its startup on sufficiently reused small inputs | Historical in-memory reads favored per-read cost | Actual open-to-close cost or memory exceeds positional reads |
| H3 | `Os.pread` can improve the Android array path or isolate interrupts | API 21 channel already uses the syscall | No meaningful array-path gain and no needed change to interruption behavior |
| H4 | lock-free mmap reads scale with threads | lease design, unmeasured | throughput flat past 2 threads |
| H5 | `AsynchronousFileChannel` can pay for independent queued reads within a buffer budget | Historical runs were slow and hit memory pressure | Bounded blocking dispatch delivers equal or better useful results and resource use |
| H6 | Virtual threads (JDK 21+) can improve bounded offloading for the target workload | JEP 444 describes carrier compensation for some blocking calls | Existing worker dispatch or completion-based I/O wins on useful latency, throughput or memory |
| H7 | `MADV_RANDOM` as a default hurts | Lucene 10 made RANDOM the default, 10.3 went back to NORMAL | M0 with hints |
| H8 | Eligible file-to-file transfers can use an in-kernel copy | JDK-8292562 | Trace the target JDK and filesystem. A buffered fallback disproves the native route for that input. |
| H9 | Buffered stream cursors eliminate frequent tiny reads | File-backed single-byte reads use the scalar path | Consumer already buffers or additional prefetch increases first-result cost |
| H10 | Nearby decoder reuse beats an index on forward or local movement | Existing reader retains decoders | Repeated distant jumps dominate and decoded caching or checkpoints save more total work |
| H11 | Batching disjoint offsets reduces syscall or round-trip cost | Independent ranges can merge or run concurrently | Overfetch, queueing or delayed first result erases the gain |
| H12 | Operation-local hints beat an open-wide random hint on mixed scans | A seek can be followed by sequential chapter reads | Extra policy work or changed readahead worsens the open-to-close workload |
| H13 | Reusable discard scratch saves channel skip allocation | Current skip allocates for each discard chunk | Discard never dominates or scratch retention outweighs the reduced allocation |
| H14 | Kotlin/Native Windows synchronous handle serialization limits throughput | Offset reads complete synchronously | Real callers have insufficient independent work, or separate handles and completion cost outweigh the gain |
| H15 | Retaining recently read bytes in pooled source streams may reduce reopen and replay in `StreamFactoryRad` | The pool indexes each stream by its next read offset. A stream ahead of the request is skipped even if it could rewind inside a retained window. | On JVM and Android, compare the current pool, ordinary `BufferedInputStream`, and bounded rewind via mark/reset or a seek-aware subclass or equivalent buffer. Use short backward seeks, forward jumps, and scans. Keep the existing path where replay savings fail to justify prefetch, first-read latency, or retained memory. |

## Conditional I/O candidates

Keep these open. Evaluate one only when an existing Kotlin consumer needs its
capability. External dependencies belong in separate modules.

* HTTP Range source (needs HTTP: own module): 206 vs 200 check, ETag/`If-Range`.
* Browser OPFS `FileSystemSyncAccessHandle.read(buf, {at})` (dedicated workers
  only).
* Browser `Blob` source on Wasm-JS (JS interop for `Blob.slice` and
  `arrayBuffer()` without a core dependency).
* Node async `FileHandle.read`; Bun `Bun.file().slice()`.
* Android `SharedMemory` (API 27) through the `ByteBuffer` source.
* Concatenated source over several sources.
* Evaluate mmap and OS advice at the available Kotlin boundary. Existing
  KMP targets can supply evidence for `madvise`, `posix_fadvise`, macOS
  `F_RDADVISE`/`F_NOCACHE`, Windows file mapping and
  `FILE_FLAG_RANDOM_ACCESS`. Linux io_uring and Windows overlapped reads remain
  completion-path candidates, with cancellation and buffer ownership as gates.
* JVM `ExtendedOpenOption.DIRECT` for one-pass scans of huge files (aligned
  buffers only).
* Interrupt-safe JVM default: reopen by path with a file-identity check, or
  `RandomAccessFile`; decided by M0 cost.
* Report per-source retained memory if automatic opens hold heap copies.
* Expose stable borrowed windows and retained owned windows separately when a
  parser needs them. A small borrow can pin a much larger mapping. Compare
  existing byte arrays, heap staging, direct buffers and scoped scratch.
* Forward disjoint ranges through a batch planner if H11 holds. `preadv`
  scatters one contiguous file range. Keep independent offsets, merging,
  coalescing, parallel reads and speculative reads as distinct choices.
* Preserve native transfer to opaque sinks. Evaluate readiness-aware transfer
  for nonblocking sinks and direct device delivery only with a caller that can
  accept it. TLS, checksums and transforms can require a buffered route.
* Consider a progressive cache only for callers that can act before a final
  size is known. A one-shot source cannot offer arbitrary seeks without storing
  bytes or independently retrieving them.
* Wasm size in the consumer's app: measure one `wasmJs` reader using only
  `byteArrayRad` against one using `open()`. Today `open()` reaches one file
  source on Wasm, so little should be avoidable. Each source added to its
  choice (OPFS, `Blob`) is linked into every app that calls it, so take this
  measurement as the baseline before adding one. Shrinking the
  linked file afterwards is not available: [wasmshake](https://github.com/sudo-kw/wasmshake)
  has no WasmGC support (read at `4941b31`), so it cannot read Kotlin/Wasm
  output. fluxo-kmp-conf's roadmap tracks that. Evidence: Vault
  `02-library/01-oss/dev-and-build-tooling/wasmshake.md`.

## Verification gaps

- [x] Exercise descriptor opens on Android API 23 and 30 with regular files,
  bounded pipes and sockets, a reliable peer error, interruption and spool
  overflow. Compile and lint against the API 21 floor.
- [x] On Android API 31 and 37, reject a pipe despite stale pathname checks,
  read ordinary and symlinked files, and release the descriptor after the last
  shared handle closes.
- [x] Open Android NIO paths on API 31 and 37, including distinct files whose
  names render as the same string. Reject a writerless pipe and preserve missing
  path errors. Read a ZIP NIO provider entry on JVM 17, 21 and 25.
- [x] Keep zero-progress fault injection separate from valid zero skip.
  `RadNoProgressTest` rejects stalled reads. `StreamAdapterContractTest` covers
  a stream that can supply bytes after a zero skip.

### Triggered modernization

<details>
  <summary>Show</summary>

* Build on Kotlin 2.5 once 2.5.0 is stable, not on a Beta: Native/JS/Wasm
  consumers need at least the compiler minor the klibs were built with. Kotlin
  2.5 drops `watchosArm32`; drop it and the deprecated x64 Apple targets (now
  declared explicitly in each module) together, listed under Removed.
  Blocked on a fluxo-kmp-conf release newer than 0.23.1: with 0.23.1,
  `./updateBaseline` on Kotlin 2.5.0 fails writing verification metadata
  ("Could not find kotlin-native-prebuilt-2.5.0-macos-x86_64.tar.gz"), as
  fluxo-kmp-conf pinned a fixed host list and Kotlin 2.5 publishes no Intel
  macOS archive. The fix is on fluxo-kmp-conf `dev`, unreleased.
* Migrate to Kotlin's built-in ABI validation only after fluxo-kmp-conf supports
  it for this project shape.
* Consider stdlib atomics only after `ExperimentalAtomicApi` is no longer
  required for the needed operations.
* Revisit `Java8BufferCompat` removal only as an explicit source-API decision.
</details>

## Release prerequisites

- [ ] **After the next fluxo-kmp-conf release whose tag contains `.github/actions/published-state`:** delete
  `actions-up-ignore` from that `uses:` line in `.github/workflows/release.yml` and run `actions-up` to pin the
  release (v0.23.1 predates the action, so actions-up would pin a tag without it).
- [ ] **Before the next Central release, size it against the shared monthly limits** (`.github/AGENTS.md`, Central
  budget rule). Configuration shows 73 publications, about 1,600 files at four per file: over the ~1,167-file
  threshold alone. Count the real bundle (publish to a scratch Maven repo, count files with their signature and
  checksums), keep Sigstore bundles on the GitHub release unless Central needs them, and only then decide: (a) the
  maintainer spends one Central validation deployment (`automaticRelease = false`, dropped afterwards) to learn
  whether Central accepts klib targets without their empty `-javadoc.jar` (about 200 files fewer; kotlinx and Ktor
  ship them, and Central's rule names only `<artifactId>-<version>.jar`); (b) release cadence (one release, then
  two months without) avoids refusal without an exemption; a higher limit is the maintainer's Sonatype request.
  Whether any fluxo-kt artifact counts as commercial (Publisher Pro) is the maintainer's call.
