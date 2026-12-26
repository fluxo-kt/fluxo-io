# fluxo-io — Agents Guide

Kotlin Multiplatform read-only random-access I/O lib. Core module
`:fluxo-io-rad`, plus Okio/kotlinx-io adapters and a BOM. **Alpha** — public API
may shift. Open source under MITNC 1.1.

Workflow / release / verification-metadata traps live in
[`.github/AGENTS.md`](.github/AGENTS.md). Auxiliary docs:
[`README.md`](README.md), [`CONTRIBUTING.md`](CONTRIBUTING.md),
[`RELEASING.md`](RELEASING.md), [`SECURITY.md`](SECURITY.md),
[`ROADMAP.md`](ROADMAP.md).

## Vibe & principles

- **Goal: the one read-I/O library you throw at any problem and get the best
  result the running device allows.** `RandomAccessData.open(…)` MUST pick the
  mechanism itself; `Rad.forX` is the explicit override, never the required path.
  An Android app that reads documents must be able to replace its own random-access
  and archive I/O with this library. Before saying it can, compare every commit on that
  code, newest first, with ours and name the line here that covers each fix; THEN read each of
  its I/O functions, wrappers outside its I/O module included, beside ours and compare what each
  does on a zero read, the end of data, an interrupt, a failed open and a failed close, and how many bytes one call asks for:
  a replacement that reads in smaller blocks passes every test and multiplies the system calls. Commit
  titles and its own passing tests show none of these, nor a failure we only log, nor a library
  that only the test classpath supplies.
  Order of work and untested claims: `ROADMAP.md`.
- **Best mechanism per runtime, with a fallback ladder** from the oldest
  supported runtime (JDK 8, Android API 21, every KMP target) up to the newest,
  experimental APIs included behind runtime detection. Choose by what works best
  there, never by deprecation status, and never cut every platform down to a
  common denominator. Platform APIs lie and break: each rung needs a fallback
  that a test exercises.
- **Defaults come from measurements**, never from reasoning alone, taken on the
  platforms the default runs on, across several metrics (throughput, latency,
  allocations, syscalls, memory) and devices: one number on one machine decides
  nothing. Until measured, a default is an untested claim listed in `ROADMAP.md`.
- **This repository is public: never name a private project, its packages, paths, files or
  users in any tracked file, commit message, branch, pull request or CI log.** A pushed
  message cannot be withdrawn without rewriting history. Describe the need ("an app that
  reads documents"), and keep private migration work in that project's own plan. Before each
  commit, read the staged diff and the message for such names.
- **Fix contract failures before tuning.** Preserve range, descriptor ownership
  and storage budgets on every fallback. Check seekability and progress
  independently of size and skip counts. Keep implementation Kotlin-first.
  Before adding a platform call or FFI, trace the existing call to the OS and
  compare equivalent results and validation.
- **Support for an external library is always optional, never required to use this one.** The core needs only the
  Kotlin standard library, on every target; support for anything else is its own module (as
  `:fluxo-io-rad-okio`), and only that module's API names the library's types. `kotlinx-coroutines` and
  `androidx-annotation` are `compileOnly`: consumers opt in. A `compileOnly` library works that way on JVM and
  Android only: a Native, JS or Wasm consumer downloads whatever the klib was compiled against. So
  `scripts/consumer-check.sh` reads every variant the core publishes and fails on any other library.
- **Minimal work per read.** Every syscall, copy and allocation on a read path
  MUST be needed; small costs repeat on every read and add up.
- **Every published artifact MUST work for three consumer kinds**: Android apps,
  KMP projects, and plain Java projects on Gradle or Maven. A build trick that
  only one of them accepts (e.g. classes for a newer JDK in a multi-release jar,
  which Android's D8 must also accept) is proven against all three first.
- **Tests use real temp files, not mocks.** Behaviour every impl must
  share lives in ONE table, `RadContract` (main code of the unpublished
  `:conformance-test` module, so adapter modules can run it too), run on every
  target (`ByteArrayRadContractTest`) and against every JVM impl over a
  temp file (`AbstractRandomAccessDataTest.contract`). A new common rule
  goes into that table, never into a per-platform copy; platform-only API
  (streams, `ByteBuffer`, `transferTo`, `readByteAt`, concurrency) is
  tested in its platform test source set. Run Android descriptor cases on Android:
  shared host tests never exercise provider pipes or asset ranges. A device run counts only when
  `adb install` printed `Success` for the app AND the test package: a refused install (another
  signature) leaves the old app in place, and its old tests pass.
  `docs/spec/random-access-data.md`
  states the same rules for future ports; change both together.
- **Public API is locked** by JVM/KLIB Binary Compatibility Validator and
  TS API dumps. Dumps under `fluxo-io-rad/api/`. Any intended ABI change
  must be reflected via `apiDump`. For Android-only overloads, run `androidApiDump`
  and `androidApiCheck`; the JVM check reads a separate artifact. CI fails on drift.
- **Java surface is shaped by file-level
  `@file:JvmName("Rad") @file:JvmMultifileClass`** on every
  `*RadAccessor.kt`. Kotlin `RadByteBufferAccessor(…)` becomes Java
  `Rad.forByteBuffer(…)`. Renaming a factory or its `@JvmName("forX")` is
  binary-incompatible even if the Kotlin name is unchanged. Cross-check
  `api/jvm/fluxo-io-rad.api` before any rename. (No custom lint enforces
  this — BCV catches the ABI side, naming is review-gated.)
- `explicitApi()` is on. New public symbols need explicit `public` + KDoc.
- `:fluxo-io-rad` opts its own code into `InternalFluxoIoApi` by compiler
  flag (`optIns` in `fluxo-io-rad/build.gradle.kts`), so internal accessors
  don't sprinkle `@OptIn`; the adapter modules opt in per file.

## Layout

- `:fluxo-io-rad` — the core; every other published module builds on it.
  - `commonMain` — `expect interface RandomAccessData` + `expect fun byteArrayRad`
    (each platform's `ByteArrayRad` is a plain internal class behind it).
  - `commonJvmMain` — JVM+Android impl set (`ByteBuffer`, mmap,
    `FileChannel`, `RandomAccessFile`, `SeekableByteChannel`, stream
    factories, async).
  - `nonJvmMain` — JS / Native / Wasm-JS / Wasm-WASI. File impls per family:
    `nixMain` (pread), `mingwMain` (ReadFile), `webMain` (Node fs; JS and
    Wasm-JS differ only in the byte copy), `wasmWasiMain` (fd_pread). Each
    exposes `openPlatformFile(path)`. Node externals take `Uint8Array` only:
    Deno's `fs` silently ignores an `Int8Array` (Kotlin/JS `ByteArray`).
  - Wasm-WASI is declared explicitly (`wasmWasi { … }`): fkc adds it only
    together with its own wasmJs. Its test task patches KGP's driver to
    preopen `/tmp` (KT-65179); a WASI module reaches no file otherwise.
- `:conformance-test` — unpublished; `RadContract` for every module's tests.
  No Android target: the core's Android host tests resolve its JVM variant
  (a filter without `JVM` fails there). The `-test` name
  makes fkc skip Dependency Guard (it bans kotlin-test on main classpaths).
- `:benchmarks` — unpublished; the workloads live once in `commonJvmMain` (`ReadWorkloads.kt`), JMH and
  androidx.benchmark only call them, so JVM and device figures always measure the same work. Its source sets are
  linked by hand (`benchmarks/gradle.properties` says why). How to run: `CONTRIBUTING.md`; earlier results and
  their limits: `benchmarks/results/README.md`.
- `:fluxo-io-rad-okio`, `:fluxo-io-rad-kotlinx-io`, `:fluxo-io-rad-coroutines` — published adapters, so the
  core stays dependency-free. They build sources with `fluxo.io.internal.radOf`
  (public, but `@InternalFluxoIoApi` at ERROR level and absent from API dumps:
  the adapters ship in lockstep with the core, consumers must not call it).
  `:fluxo-io-bom` pins all published modules to one version; each module depends
  on it as a `platform`, so Gradle auto-upgrades a stale adapter to match the
  core (a strict version would block single upgrades). New published module ⇒
  add it to the BOM constraints AND depend on the BOM, and to `release.yml`, `RELEASING.md` and `compat/`.
  Inside any `SharedCloseable` subclass, a name `close` resolves to the member
  function, never to a function-typed property: name such properties otherwise.
- Root `build.gradle.kts` — umbrella via `fkcSetupRaw {…}`; Kover coverage is the
  aggregation settings plugin in `settings.gradle.kts` (`-Pkover` enables it).
- **NEVER put `android.jar` on a JVM compile classpath** (e.g. `compileOnly` in
  `commonJvmMain`): it carries Android's newer `java.*` members
  (`InputStream.readAllBytes`), which beat the Java 8 API limit, so the JVM build
  compiles calls that crash on Java 8. Shared JVM code reads Android facts by
  reflection (`ANDROID_SDK_INT`); Android-only code lives in `androidMain`.
- `gradle/libs.versions.toml` — version+toolchain SoT; per-pin rationale
  lives in catalog comments.
- `config/{detekt.yml,lint.xml}`; `.editorconfig` (ktlint_official,
  line=100, indent=4 for `.kt`/`.kts`).

## Core architecture

- `RandomAccessData` is `expect interface` annotated
  `@SubclassOptInRequired(InternalFluxoIoApi::class)`. JVM `actual` adds
  `Closeable`, `ByteBuffer` reads, `asInputStream()`, `transferTo`,
  `readByteAt`.
- **Expose a platform implementation to common code through an
  `expect fun` factory, never an `expect class` extending `BasicRad`.** The
  common-metadata compiler demands every abstract `BasicRad` hook in the
  `expect class` too, test compilations never run that check, and the
  break shows only in `build`/publishing (`compileCommonMainKotlinMetadata`).
- **The obvious entry point is `RandomAccessData.open(…)` in Kotlin and Java**
  (maintainer ruling; no `Rad.open`). Overloads live on the interface's
  companion: `@JvmStatic` members of the JVM `actual companion`, Kotlin
  extensions on the companion for Android-only types (Java sees those as
  `RadAndroid.open(RandomAccessData.Companion, pfd)`: the JVM companion cannot
  name Android types), and
  `AsyncRandomAccessData.Companion` extensions for natively async sources.
  The explicit `Rad.forX` factories stay.
- **Handles and slices (`fluxo.io.internal.RadHandle`).** A factory or
  `share()` returns a *handle*: it holds one ownership of the
  `SharedDataAccessor` (`SharedCloseable` refcount) and must be closed
  once; the resource is released when the last handle closes. `slice()`
  returns a *view*: owns nothing, close is a no-op, so views cannot leak.
  **A closed handle never reads, nor do its slices**, even while another
  handle keeps the data open: `ensureOpen()` (one volatile read) runs first
  in every `final` public read of `BasicRad`, and implementations override
  only the protected `…0` hooks, so no fast path can skip it. Why strict:
  otherwise a read-after-close succeeds or fails depending on unrelated
  handles, hiding the caller's bug. Applies to ByteArray too (one rule for
  every impl and future ports). `close()` is idempotent per handle
  (a double close must not give back the ownership twice, which would free
  data other handles use: `IOException` for files, **JVM `SIGABRT`** for
  mmap/direct `ByteBuffer`). `subsection()` is deprecated as
  `slice(p, l).share()`. Regressions run on every impl as `RadContract`
  cases ("closing a handle twice gives back one ownership", "a closed
  handle and its slices never read", "every read path of a closed handle
  and its slices throws"); only the ByteArray run can catch a missing
  `ensureOpen`, since resource-backed impls still fail via the lease.
- **Every access to a releasable resource runs inside
  `SharedCloseable.withLease { … }`**, the only read-after-close guard.
  A lease is one atomic add, granted only while an owner exists; once the
  last owner closes, new reads fail with `IOException` and in-flight ones
  finish. The release (unmap, pool drain, handle close) runs when the last
  owner AND the last lease are gone, so it can never free state under a
  read (mmap/direct `ByteBuffer` → native **SIGABRT**; StreamFactory →
  leaked stream), and `close()` never waits for readers. So no monitor is
  needed for safety: ByteBuffer reads use absolute `get`/`duplicate()` and
  run in parallel. Keep the lease inside the accessor (`api` is `private`
  there), never in `AccessorAwareRad`: per-impl perf overrides
  (`readByteAt0`, `read(ByteBuffer, position)`, `transferTo`) bypass the
  base `read`. ByteArray needs no lease (nothing to release). Sequential
  read-after-close is rejected earlier, at the handle; the lease matters
  when a close races an in-flight read, which `RadConcurrentCloseTest`
  latch-freezes (no sleeps). Handle tests cannot see a missing lease (the
  handle's closed check throws first): `RadAccessLeaseTest` calls every
  accessor method after close and names any that skips the lease. A new
  accessor method goes into that list.
- `SharedDataAccessor` owns the JVM resource and the only
  `read(bytes, position, offset, length)` primitive.
  `onSharedClose()` is `final`; release the API in
  `protected open fun releaseApi()` — the template always closes the
  `resources` array even if release throws (`SharedDataAccessorReleaseApiTest`).
  `AccessorAwareRad<A>` (common, every platform) wraps it with offset/size + bounds checks
  (`fluxo.io.util.IoUtil`). `BasicRad` (expect/actual) carries the JVM
  common impl: `readByteAt`, `transferTo`, `read(ByteBuffer, position)`,
  suspend wrappers, `Java8BufferCompat`-based buffer handling.
- **`Thread.interrupt()` cooperation**: `BasicRad.readFully` and
  `readByteAt` check `Thread.currentThread().isInterrupted` (the flag stays
  set) and throw `IOException("Thread interrupted")`; `FileChannel` reads throw
  `ClosedByInterruptException`. An interrupt during a read closes the `FileChannel`
  for everyone sharing it and can deadlock them, so **NEVER let two readers share a
  `FileChannel` the library opened: files go through `ChannelPerReader`** (`fileRad`,
  Android descriptors), whose KDoc holds the reasons. Only a channel or stream the
  caller passed in, and paths of other NIO providers, stay unrecoverable.
- **No suspend function may block its caller.** Async reads go through
  `AsyncRandomAccessData`; the core holds that interface and the sources that need no threads (Node, `Blob`), and
  `:fluxo-io-rad-coroutines` everything that runs blocking calls elsewhere, opening included. Never add such an
  adapter to the core or ask callers to supply the offloading: only a coroutine library can see a cancelled
  caller, so without it a queued read runs for nobody, and a caller-supplied function makes the simplest read
  unreadable. The adapter takes over the handle it wraps (`rad.share().asAsync()` keeps `rad` usable).
  Keep cancellation, shared-handle survival and buffer reuse separate. The old
  `readAsync`/`readFullyAsync` blocked the caller and are ERROR-deprecated
  for one release; never call them from library code (ERROR level breaks
  our own compile) — use the `…0` hooks.
- `@Blocking` is `expect annotation @OptionalExpectation`; JVM
  typealiases `org.jetbrains.annotations.Blocking`. Put `@Blocking`,
  `@ThreadSafe` and `@CallSuper` only on `commonMain` and JVM/Android
  sources: with no `actual`, a source set built for native targets alone
  rejects them ("can only be used in common module sources"), and the native
  CI shards build `nonJvmMain` exactly that way. The `expect` declarations
  already carry them for every platform.
- Logging: single global hook
  `setFluxoIoLogger((String, Throwable?) -> Unit)`. No SLF4J. Don't add
  one.
- Public coroutine wrappers around JDK NIO async channels live in
  `fluxo.io.nio` (`aLock`, `aRead`, `aWrite`, `aAccept`, `aConnect`) — they
  cancel-and-close-on-coroutine-cancellation, so reusing the underlying
  `Async*Channel` after cancellation is unsafe.

## Build, test, regen baselines

```
./gradlew build                    # full verify (CI runs it split into per-target shards): check (BCV apiCheck, kover, detekt, AGP lint wiring, depGuard, tests) + assemble
                                   # `check` alone never compiles common metadata (compileCommonMainKotlinMetadata), where expect/actual breaks show
./gradlew :fluxo-io-rad:jvmTest    # JVM unit tests
./gradlew detektAll mergeLintSarif # lint verdict (Detekt, Android Lint) for every module, run BOTH before each commit; `KMP_TARGETS=COMMON_JVM` limits the targets, and any such filter needs `-x klibApiCheck` beside `apiCheck` or `build`, because a filtered klib dump always differs (plain `detekt` is NO-SOURCE here: checks zero files, exits 0)
./gradlew :fluxo-io-rad:apiDump    # refresh BCV after intentional API change
./updateBaseline                   # CANONICAL regen: verification metadata+yarnLock+apiDump+depGuardBaseline (CI=true RELEASE=true, no build/config cache, isolated .gradle/update-baseline home unless GRADLE_USER_HOME is set)
```

- Configuration cache is on with `problems=fail` and `max-problems=0`.
  Don't capture `Project` or build-script instances in task actions.
  A configuration-cache hit skips configuration and its side effects: a task action MUST
  create what it needs (e.g. `temporaryDir` is created only when configuration reads it).
  Local builds keep old `build/` output and hide this; CI's fresh checkouts do not.
  After a Kotlin, AGP or Gradle bump, run the `api` and `codeql` shard tasks of `build.yml` in a fresh clone
  before the push: a check whose producer went silent still passes here on the previous output.
- Tests use `runTest(timeout = 9.seconds)`. Concurrency is exercised by
  `AbstractRandomAccessDataTest.testConcurrency` against a real temp file.
- Lincheck models must keep each `@Operation` to one API action. Do not
  combine mutation plus later observation (for example `close(); isOpen`)
  in one operation; expose the observation as a separate operation or
  deterministic regression test.
  NEVER throw an invariant failure inside an operation: Lincheck compares with a
  sequential run of the same code, where the throw is a legal result, so the
  test cannot fail. Record it; fail in a `@Validate` method. Prove red with a
  planted defect.
- A planted defect counts as red only when the log names the target test FAILED on an
  assertion: a `--tests` filter that matches nothing also exits 1 ("No tests found"). Filter
  by the class name, which can differ from the file name (`RandomAccessDataByteBufferTest.kt`
  holds `RadByteBufferAccessorTest`).
- Code whose tests run only in CI (mingw, Linux native): a fix is DONE only when
  that job is green on the fix commit (`gh run list --commit <full sha>`). A
  local compile proves nothing about behaviour.
- CI runs across macOS/Windows/Ubuntu; Gradle runs on JDK 21, JVM tests also on 8, 17 and 25.
- For workflow / release / verification-metadata traps see
  [`.github/AGENTS.md`](.github/AGENTS.md).

## Adding a new RAD impl (canonical recipe)

1. Any platform: `internal class FooRad(access, offset, size, owner: RadHandle? = null) :
   AccessorAwareRad<FooAccess>(access, offset, size, owner)`. Inner
   `FooAccess(api, resources) : SharedDataAccessor(resources)` exposes
   `size: Long` + `read(bytes, position, offset, length)`.
   `view0(access, globalPosition, length, owner)` returns
   `FooRad(access, globalPosition, length, owner)`: same `access`; the
   handle lifetime is inherited from `RadHandle`, never reimplemented.
2. Keep `api` `private` in `FooAccess`; every `FooAccess` method that
   touches it runs inside `withLease { … }` (read-after-close UAF/leak).
   Optional perf overrides (`read(ByteBuffer, position)`,
   `transferTo(WritableByteChannel, …)`, see `FileChannelRad`) call such
   leased `FooAccess` methods, never the resource directly. Add every
   `FooAccess` method to `RadAccessLeaseTest` (JVM): handle-level tests
   pass without the lease.
3. Public factory in `FooRadAccessor.kt` with
   `@file:JvmName("Rad") @file:JvmMultifileClass` and `@JvmName("forFoo")`
   per overload. Mark `@Blocking` if the constructor opens resources.
4. Test: extend `AbstractRandomAccessDataTest(factory)` (JVM) or call
   `RadContract.verify { bytes -> … }` from that platform's test set; the
   factory must open the bytes it is given.
5. Run `./updateBaseline`. Inspect `api/jvm/fluxo-io-rad.api` diff
   before committing.
6. **Adding a new submodule** needs no workflow edit: CI runs root tasks
   (`build`, `allTests`, `apiCheck`) that cover every module.

## Conventions and traps (library / build)

- **Mmap limit**: one `RadByteBufferAccessor` mapping is limited to
  `Int.MAX_VALUE` bytes. Its long file offset can select a smaller range
  inside a larger file.
- **Don't recommend `RadAsyncFileChannelAccessor`**: slowest source in the
  ancestor benchmarks and direct-buffer OOM-prone (its deprecation is not the
  reason). Same for `RadMemoryMappedAccessor` →
  `RadByteBufferAccessor`.
- **`fluxo.io.nio.Java8BufferCompat`** (`flipCompat`, `clearCompat`, …)
  must be used in JVM source, tests included, instead of raw `Buffer.flip()` to dodge the
  JDK 9 covariant-override `NoSuchMethodError`. It's intentionally kept
  for source compatibility — see `ROADMAP.md` "Triggered modernization".
- **Coroutines is `compileOnly`** in lib code. Consumers using suspend
  APIs must depend on `kotlinx-coroutines-core`. Blocking code MUST NOT call it (no `runBlocking`):
  a Java project without it crashes. `RadWithoutCoroutinesTest` reads every file factory that way.
- **AGP 9 Android-KMP trap:** `androidMain` must explicitly depend on
  `commonJvmMain` here, otherwise Android compilation cannot see JVM
  actuals. Consumer keep rules are not published by default (the core needs none); use
  `android.optimization.consumerKeepRules { publish = true; file(...) }`
  and verify `bundleAndroidMainAar` contains `proguard.txt`. The Android Lint
  verdict is the root `mergeLintSarif` (part of `build`): it fails on every finding outside the
  baselines, while `lintAndroidMain` exits 0 with the finding in its report, so NEVER take
  its success as a pass. Fix a call above minSdk (NewApi) with `@RequiresApi` or a
  version guard, never a Lint baseline entry: a baselined call still crashes
  old devices.
- **Never re-add the well-known Linux-only Gradle build service** (`jit` +
  `pack`). It does not support KMP (`jitpack#3853`); this lib has
  Apple/Native targets, so its build emits a broken metadata-incomplete
  artifact. Removal + the repository ban are correct — keep both. (See
  also `.github/AGENTS.md` "Release publication".)
- **JVM floor is Java 8** (`javaLangTarget=1.8`; 0.1.0 shipped at 8, raising it breaks
  consumers). Published JVM code gets `-Xjdk-release=1.8`/`--release 8` (fluxo-kmp-conf
  `useJdkRelease`, main code only). Tests compile against the build JDK's API and also run on 8 (`jdk8`
  CI lane): wrap JDK 9+ calls in `if (JAVA_9_PLUS)`, never delete such checks.
- Build floors are deliberate: `androidMinSdk=21`,
  `kotlinLangVersion=2.2` (maintainer ruling: the library follows the newest
  compiler that still accepts this language version). Native/JS/Wasm consumers
  need at least the library compiler's minor version (a klib built by 2.4.20
  fails on 2.3.21, works on 2.4.0, so 0.2.0 needs 2.5; `scripts/consumer-check.sh` proves it), and so
  does a consumer's shared `commonMain` code, since only Kotlin 2.5 reads the published archive. JVM
  consumers need only one minor below the language version (2.1.21 compiles and
  runs against language 2.2).
  Detekt supports at most Kotlin language 2.1, so fluxo-kmp-conf clamps
  Detekt's `--language-version` and logs it; that log is expected.
- Okio and kotlinx-io are used only by their adapter modules
  (`:fluxo-io-rad-okio`, `:fluxo-io-rad-kotlinx-io`); the core never depends
  on them. Benchmarks (JMH via kotlinx-benchmark; androidx.benchmark on devices)
  MUST live in the unpublished `:benchmarks` module, never in test source sets:
  test lanes stay fast, and the benchmark dependencies never reach a published
  module.
- JSR305 stays at `3.0.2`; upstream has no newer release.
- Atomics are the mapping in `fluxo.io.internal` (`Atomics.common.kt`). Never bring AtomicFU back: every Native,
  JS and Wasm consumer would have to download it. `kotlin.concurrent.atomics` replaces the mapping once it is stable.
- Current warning debt is upstream/plugin-shaped: Detekt calls deprecated
  Gradle `ReportingExtension.file`, Dokka, Kover, BCV and Detekt call
  `Configuration.setVisible`, gradle-doctor calls `Project.getProperties`
  (find owners with `-Dorg.gradle.deprecation.trace=true`), Kotlin/JS resolves `*NpmAggregated`
  during configuration, and `Java8BufferCompat` keeps Kotlin internal
  `InlineOnly` for source-compatible Java 8 buffer wrappers.
- Generated/build outputs (`build/`, `.gradle/`, `.kotlin/`) — never edit;
  never commit. `.kotlin-js-store/yarn.lock` is tracked baseline output
  regenerated via `./gradlew kotlinUpgradeYarnLock` (run by
  `./updateBaseline`); do not edit other `.kotlin-js-store/` files.
- Project flags in `gradle.properties` (`MAX_DEBUG`, `COMPOSE_METRICS`,
  `USE_KOTLIN_DEBUG`, `LOAD_KMM_CODE_COMPLETION`) are read by
  `fluxo-kmp-conf`; semantics live in that plugin.

## Process

- **Conventional commits required** (strict type set: `CONTRIBUTING.md`).
  Keep history flat (`--ff-only`); FF merges are triggered by an exact
  `/ff` or `/fast-forward` PR comment after the workflow verifies the
  commenter has write/maintain/admin permission. See `.github/AGENTS.md`
  for the `GITHUB_TOKEN` recursion-guard side-effects.
- **`.githooks/pre-commit` runs `scripts/VerifyBuildPolicy.java` on exactly what each commit carries; enable it once per clone with `git config core.hooksPath .githooks`.** The policy judges workflow AND guide text (banned runner literals, SHA-only `uses:`), which `act`, `actionlint` and green tests never check, so an edit committed on those alone lands red. It takes under a second; without a working Java it warns and lets the commit through, and then you run `java scripts/VerifyBuildPolicy.java .` yourself before pushing.
- **Don't strand local-only branches.** Push WIP to `origin` (bus-factor;
  a single local copy is what stranded the toolchain modernization).
  Divergence happens — expect to rebase onto `origin/dev` before an
  `--ff-only` land.
- **Before tagging ANY release, test-release it and build every consumer against that artifact**, because a green `check` builds no POM and tests no published artifact: run `./gradlew publishToMavenLocal -Dmaven.repo.local=<scratch>` (never the real `~/.m2`) and `scripts/consumer-check.sh` (a KMP project and a plain Java project on Maven; no Android app: build a real one, with its own I/O tests, on the same repository). Then pin the version in each consumer on this device (every local checkout whose `gradle/libs.versions.toml` names `fluxo-io`), put `mavenLocal()` first in its repositories, and build it with the same `-Dmaven.repo.local`. Compare every module's POM field by field with the one Maven Central serves for the latest release. A defect found after the tag costs another release. **Before the version bump, every open plan or roadmap item that changes this library lands in the release or is written down as waiting, with its reason:** a fix known before the tag and left out costs a whole second release.
- **Before judging an API break, check what Maven Central actually serves**
  under every coordinate this library has used (`fluxo-io` up to 0.1.0,
  `fluxo-io-rad` after). Git tags list candidate releases only.

## Surprises rule (READ THIS)

**If anything in this repo surprises you — a build flag, a hidden opt-in,
a deprecated alias still wired up, an ABI-dump diff that looks innocent
but isn't — TELL THE USER and append a brief note here in `AGENTS.md`
(library/architecture) or `.github/AGENTS.md` (workflow/release/
verification) so the next agent doesn't have to relearn it.**
Memory > recovery.

## Pointers

- User-facing usage / platform matrix → `README.md`
- Commit + PR rules → `CONTRIBUTING.md`
- Release flow → `RELEASING.md`
- Open work, in order → `ROADMAP.md`
- Build behaviour comes from `io.github.fluxo-kt.fluxo-kmp-conf`
  (`fkcSetupRaw`/`fkcSetupMultiplatform`); when something Gradle-side is
  mysterious, read that plugin's source — not this repo.
