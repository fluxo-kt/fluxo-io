# Fluxo IO

![Stability: Alpha](https://kotl.in/badges/alpha.svg)
[![Kotlin Version][badge-kotlin]][badge-kotlin-link]
[![Build](../../actions/workflows/build.yml/badge.svg)](../../actions/workflows/build.yml)
[![License: MITNC-1.1](https://img.shields.io/badge/License-MITNC--1.1-red.svg)](LICENSE)

![Kotlin Multiplatform][badge-kmp]
![JVM][badge-jvm] ![badge][badge-android] ![badge][badge-android-native]
![badge][badge-ios] ![badge][badge-watchos] ![badge][badge-tvos] ![badge][badge-mac]
![badge][badge-win] ![badge][badge-linux]
![badge][badge-js] ![badge][badge-wasm] ![badge][badge-wasi]

---

> [!CAUTION]
> **⚠ Work-In-Progress**.
> **API may be not completely stable yet!**<br>
> **The automatic choice is not tuned by [benchmarks](benchmarks/results/README.md) yet.**


### How to use

```kotlin
// in the `build.gradle.kts` of the target module.
plugins {
  kotlin("multiplatform") version "2.2.21"
}
dependencies {
  implementation("io.github.fluxo-kt:fluxo-io:0.1.0")
}
```

`0.1.0` is the latest published version. From `0.2.0` the coordinate becomes
`io.github.fluxo-kt:fluxo-io-rad`. The rest of this README describes `0.2.0`,
which is not published yet: `0.1.0` has only the `Rad…Accessor` factories
(`Rad.forX` from Java), without `open`, `slice`, `share`, `asAsync` or the
adapter modules.

Use only versions that exist in Maven Central or the Central Portal snapshot
repository. This module is alpha; do not assume unpublished coordinates are
available.


Library provides cross-platform [`RandomAccessData`][RandomAccessData]
abstraction for effective read-only random access to binary data: positional
reads, no-copy `slice`s, and shared handles that free the resource when the
last one closes.

```kotlin
RandomAccessData.open("data.bin").use { rad ->
  val header = ByteArray(16)
  rad.readFully(header, position = 0)
  val body = rad.slice(16) // a view to the end: no copy, nothing to close
}
```

These reads block the calling thread. For coroutines, add `fluxo-io-rad-coroutines`:

```kotlin
AsyncRandomAccessData.open("data.bin").use { data ->
    val count = data.read(buffer, position = 100)
}
```

Neither opening nor reading blocks the caller, on any platform with threads, and Node reads
with its own asynchronous `fs`. A cancelled read that has not started never runs; one that is
running is waited for, so your buffer is yours again when the call ends. For other sources
(Android descriptors, streams), use `rad.asAsync()`. In a browser, read a `Blob` with
`AsyncRandomAccessData.open(blob)` from the core.

| Platform           | `RandomAccessData.open(path)` reads with  | Also                                                  |
|:-------------------|:------------------------------------------|:------------------------------------------------------|
| JVM                | `FileChannel` positional reads            | `open(File)`, `open(Path)` (also from Java)           |
| Android            | `FileChannel` positional reads            | `open(ParcelFileDescriptor)`, `open(AssetFileDescriptor)` |
| Apple, Linux, Android Native | `pread`                         |                                                       |
| Windows (mingw)    | `ReadFile` at an offset                   |                                                       |
| JS, Wasm-JS        | Node `fs` (Node, Bun, Deno)               | `AsyncRandomAccessData.open(path)`; JS: `open(blob)`  |
| Wasm-WASI          | `fd_pread` under a preopened directory    |                                                       |
| All                | —                                         | `RadByteArrayAccessor(bytes)`                         |

Fluxo's JS path factory requires Node-compatible `fs`. In a browser, open a
`Blob` instead.

Which one when (JVM/Android):

|                                        API | Use when                                                         |
|-------------------------------------------:|:-----------------------------------------------------------------|
|                 `RandomAccessData.open(…)` | Default for files: safe if the file shrinks, any size            |
| [ByteBufferMmap]<br>_(memory-mapped file)_ | Hot random reads of a stable range of at most `Int.MAX_VALUE` bytes |
|                               [ByteBuffer] | Data already in a `ByteBuffer`                                   |
|                                [ByteArray] | Data already in memory                                           |
|                              [FileChannel] | An open channel or descriptor you hand over                      |
|                         [RandomAccessFile] | An open `RandomAccessFile` you hand over                         |
|                      [SeekableByteChannel] | Any other seekable channel (e.g. zip file systems)               |
|                [() -> InputStream] Factory | Only streams exist; each read may reopen and skip                |
|                  [() -> DataInput] Factory | Same, for `DataInput`                                            |
|        [() -> ReadableByteChannel] Factory | Same, for blocking channels                                      |

On Android, `open(File)` and string paths check the opened file and reject named
pipes without waiting for a writer. This also covers absolute `Path` values on
Android's built-in Linux file system whose names round-trip through a string.
Other `Path` values use their NIO provider. Descriptor opens use positional
reads for regular files. Pipes and sockets copy up to 8 MiB of input into heap by default.
To make a larger stream seekable, pass an app-private cache directory and a byte limit to
`RandomAccessData.open(descriptor, cacheDirectory, maxBytes)`. If the caller
only reads forward, use the provider stream directly. An asset with a known
length stops at that length.

> [!TIP]
> On JVM and Android, `ByteBuffer` reads, `transferTo(channel)`, an `InputStream` view and a
> `SeekableByteChannel` view (`asSeekableByteChannel()`, Android 7+) are provided for existing APIs.
> The channel view lets archive readers such as Apache Commons Compress work on any source or slice.

Support for other libraries is optional: the core needs only the Kotlin standard library, on every
platform. Add an adapter module only if you use Okio, kotlinx-io or coroutines. The `fluxo.io.nio` channel functions
(`aRead`, `aWrite`, …) need `kotlinx-coroutines-core`.

Adapters call the core's internal API, so they must match its version: Gradle aligns them on its own (every module depends on
`io.github.fluxo-kt:fluxo-io-bom`).

With Maven, import that BOM and add `-jvm` to each artifact name, e.g. `fluxo-io-rad-jvm`: the names
without it hold no JVM classes, and Maven cannot follow them to the right artifact as Gradle does.

- `io.github.fluxo-kt:fluxo-io-rad-coroutines`: `AsyncRandomAccessData.open(path)` and
  `RandomAccessData.asAsync()`.
- `io.github.fluxo-kt:fluxo-io-rad-okio`: `RandomAccessData.open(FileHandle)`,
  `RandomAccessData.asFileHandle()` and `RandomAccessData.source(position)`.
- `io.github.fluxo-kt:fluxo-io-rad-kotlinx-io`: `RandomAccessData.open(Path)` for a kotlinx-io
  `Path`, and `RandomAccessData.asRawSource(position)`.

To parse numbers and text today, use the library you already have. With Okio, keep
`val handle = rad.share().asFileHandle()`, read from `handle.source().buffer()` and move with
`handle.reposition(source, position)`. With kotlinx-io, read from `rad.asRawSource(position).buffered()`;
Ktor takes that same source as `ByteReadChannel(source)`.

[RandomAccessData]: fluxo-io-rad/src/commonMain/kotlin/fluxo/io/rad/RandomAccessData.common.kt

[ByteArray]: fluxo-io-rad/src/commonMain/kotlin/fluxo/io/rad/RadByteArrayAccessor.kt
[ByteBuffer]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/ByteBufferRadAccessor.kt
[ByteBufferMmap]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/ByteBufferRadAccessor.kt
[FileChannel]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/FileChannelRadAccessor.kt
[RandomAccessFile]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/RandomAccessFileRadAccessor.kt
[SeekableByteChannel]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/SeekableByteChannelRadAccessor.kt
[() -> InputStream]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/StreamFactoryRadAccessor.kt
[() -> DataInput]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/StreamFactoryRadAccessor.kt
[() -> ReadableByteChannel]: fluxo-io-rad/src/commonJvmMain/kotlin/fluxo/io/rad/StreamFactoryRadAccessor.kt

<details>
  <summary>History notes</summary>

_The first steps of the implementation were dated 2021-03-31 (2d87ec044f5801cd3ad8cc31ac380b17fa31d44a)._<br>
_Open-source since 2024-06-16._
</details>


### Related or alternative projects

* [Okio](https://github.com/square/okio)
* [Kotlinx IO](https://github.com/Kotlin/kotlinx-io)
* [Ktor IO](https://github.com/ktorio/ktor/tree/main/ktor-io)
* [DitchOoM Buffer](https://github.com/DitchOoM/buffer)
* [Karma Krafts kMMIO](https://git.karmakrafts.dev/kk/kmmio) (Lightweight KMP MMIO)


### Versioning

Uses [SemVer](http://semver.org/) for versioning. <br>
For the versions available, see the [tags on this repository](../../tags).


### License

[![License: MITNC-1.1](https://img.shields.io/badge/License-MITNC--1.1-red.svg)](LICENSE)

Open source under [MITNC 1.1](LICENSE) (MIT + No Capture). Use, change, ship and sell it
freely, unless you are an AI lab that section 2(a) of the license excludes. Copies of the library
keep the license text. You can still show the code to an AI service for your own work. Releases up to 0.1.1 stay under Apache-2.0.
A few parts adapted from Apache-2.0 projects keep that license; [NOTICE](NOTICE) lists them.


[badge-kotlin]: http://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoWidth=10&logoColor=7F52FF&labelColor=2B2B2B
[badge-kotlin-link]: https://github.com/JetBrains/kotlin/releases

[badge-kmp]: http://img.shields.io/badge/Kotlin-Multiplatform-7F52FF?logo=kotlin&logoColor=7F52FF&labelColor=2B2B2B
[badge-jvm]: http://img.shields.io/badge/-JVM-530E0E?logo=data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAA4AAAAOCAMAAAAolt3jAAAAh1BMVEUAAABTgqFTgJ9Yg6VTgqFSg6FUgaFTgZ9TgqFSg6FSgqJTgp/ncABVgqRVgKpTg6HnbwDnbwBTgqDnbwDocADocADnbwDnbQBOgJ1Vg6T/ZgDnbwDnbwDnbwBTgqHnbwBTgqBTgqJTgaDnbgDnbwDnbgBVgqFRgqNRgKLpbQDpcQDjcQDtbQD42oiEAAAALXRSTlMAQyEPSWlUJqlwXllQKgaijIRmYFY3Lx8aEwXz5dLEta+ZlHZsQTkvLCMiEg6oPAWiAAAAfklEQVQI102LVxKDMBBDtbsugDGdUNJ7vf/5MjAJY33pjfTwz2eFMOk1pLrAuMBzX7fN8m63XXkJvAKbJjDPXbp+/3rmBa+xBIQY4EhXxiSKLLCbZn1n9qQy0WrC3pkqUYx+VgebH/MomhecDsqyyMAPopsA4p2O4zhxhsh+ASqXBd13PdMrAAAAAElFTkSuQmCC
[badge-android]: https://img.shields.io/badge/-Android-0E3B1A?logo=android&logoColor=3DDC84
[badge-android-native]: https://img.shields.io/badge/-Android%20Native-0A7E07?logo=androidstudio&logoColor=3DDC84&labelColor=2B2B2B

[badge-ios]: http://img.shields.io/badge/-iOS-E5E5EA?logo=apple&logoColor=64647D
[badge-mac]: http://img.shields.io/badge/-macOS-F4F4F4?logo=apple&logoColor=6D6D88
[badge-watchos]: http://img.shields.io/badge/-watchOS-C0C0C0?logo=apple&logoColor=4C4C61
[badge-tvos]: http://img.shields.io/badge/-tvOS-808080?logo=apple&logoColor=23232E

[badge-win]: http://img.shields.io/badge/-Windows-00ADEF?logo=windows&logoColor=FCFDFD
[badge-linux]: http://img.shields.io/badge/-Linux-6E1F7C?logo=linux&logoColor=FFF6DB
[badge-js]: http://img.shields.io/badge/-JavaScript-F8DB5D?logo=javascript&logoColor=312C02
[badge-wasm]: http://img.shields.io/badge/-WASM.JS-654FF0?logo=webassembly&logoColor=FCFDFD
[badge-wasi]: http://img.shields.io/badge/-WASM.WASI-F72585?logo=webassembly&logoColor=FCFDFD
