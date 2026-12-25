# Contributing guidelines

If you would like to contribute, you can do so through GitHub by
forking the repository and sending a pull request.

Please make every effort to follow existing conventions and style to keep the code
as readable as possible.

Please also make sure your code is ready by running:<br>
`./gradlew build` (what CI runs; `check` alone skips the common-metadata compilation that catches expect/actual mismatches).

For Android descriptor or `BufferUtil` changes, connect a device and run
`KMP_TARGETS=COMMON_JVM ./gradlew :fluxo-io-rad:connectedAndroidDeviceTest`. This exercises real asset
ranges, pipes, and descriptor cleanup. JVM and Android host tests use SDK stubs.

To compare JVM coverage, run `KMP_TARGETS=JVM ./gradlew jvmTest koverXmlReport -Pkover`
on each revision. The report task alone can succeed without running the tests.

### Benchmarks

The unpublished `:benchmarks` module times a full read, a copy to a file and 3,000 random reads for every
source, with 8 KB to 256 KB buffers. The JVM and Android run the same code (`ReadWorkloads.kt`).

- JVM: `KMP_TARGETS=JVM ./gradlew :benchmarks:jvmBenchmark`. The full matrix takes hours, so for one
  question build the jar with `:benchmarks:jvmBenchmarkJar` and pass JMH a filter:
  `java -jar benchmarks/build/benchmarks/jvm/jars/*-JMH.jar RandomRead -p bufferSize=65536 -p source=MAPPED,FILE_CHANNEL`.
  Add `-prof gc` for allocations.
- Android: connect a real device and run
  `KMP_TARGETS=COMMON_JVM ./gradlew :benchmarks:connectedAndroidDeviceTest`. An emulator shows only that they run.
- After changing a benchmark, run `./gradlew :benchmarks:jvmSmokeBenchmark`: it calls each one once, and its
  figures mean nothing.

Close other work first, and compare results only from the same machine. Earlier results and what they show:
[benchmarks/results](benchmarks/results/README.md).

### Rules

- If updated dependencies, don't forget to call `./gradlew dependencyGuardBaseline`

- Get working code on a personal branch with all tests before you submit a PR.

- Please, try to keep the git history flat and clean. Avoid merge commits (except for hotfix branches).

- Don’t change public API lightly, avoid if possible, and include your reasoning in the PR if essential.
  It causes pain for users of the library, and sometimes runtime errors.

- The core module stays dependency-free: anything that needs a dependency goes in its own module.
  Open an issue before major new functionality.

- Use [conventional commits](https://conventionalcommits.org/) specification for commit messages.
  Please use this format for PR titles too.

**The expected commit message format is:**

> type(scope): description
* The `type` MUST be one of: `feat`, `fix`, `test`, `build`, `ci`, `docs`, `perf`, `refactor`, `style`, `chore`, `i18n`, `deps`, `misc`, `revert`.
* The `scope` is optional, but recommended. Any string is allowed; it should indicate what the change affects.
* The `description` MUST be pithy and direct short summary of the code changes.
* The `description` MUST be in the imperative, present tense: "change" not "changed" nor "changes".
* A longer commit body MAY be provided after the short description, providing additional contextual information about the code changes. The body MUST begin one blank line after the description.
* One or more footers MAY be provided one blank line after the body. Each footer MUST consist of a word token, followed by either a :<space> or <space># separator, followed by a string value.
* The `BREAKING CHANGE` footer MAY be provided if this commit introduces a breaking change. The `BREAKING CHANGE` footer MUST contain a description of the breaking changes, a justification for why the breaking changes were introduced and any migration notes required.
* See [conventionalcommits.org](https://conventionalcommits.org/) for more details.

<small>_The [commitizen CLI](https://github.com/commitizen/cz-cli) can help to construct these commit messages (but it's not required)._</small>

Examples:
* `build(deps): bump Name Of Lib version to "17.0.2"`
* `docs: fix a typo in README.md`
