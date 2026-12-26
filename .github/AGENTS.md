# `.github/` — Workflow, release & verification traps

Scope: `.github/workflows/`, `dependabot.yml`, dependency-graph submission,
verification-metadata, Central Portal release. Library architecture and
language traps live in the **root `AGENTS.md`** — read that first.

## Commit & PR

- **Workflow or build-script edit ⇒ run `./gradlew verifyBuildPolicy` before
  commit** (seconds). It enforces workflow invariants (e.g. no `branches-ignore`
  on Build); `build` runs it, `detektAll` does NOT.
- **Conventional commits required** (strict type set: see `CONTRIBUTING.md`).
- Keep history flat (`--ff-only`). FF merges are triggered by an exact `/ff`
  or `/fast-forward` PR comment; `pr-fast-forward.yml` first verifies the
  commenter has write/maintain/admin permission.

## Build shards (`build.yml`)

**CI headroom:** "CI design MUST retain 8–15× headroom (shared CI runner could
be ~15x slower)." Lane budgets (5 min per complete routine lane) apply on normal
hardware. On CI, set every step timeout to ≥15× the local time of its tasks.
It is NOT a time limit on CI jobs: quote it, NEVER restate or compute a limit
from it. Deep flows (benchmarks, release, long full-test runs) sit outside lane
budgets. Speed never costs soundness, fidelity or cleanup; it comes after
correctness and design.

One job per target family runs the slow toolchains in parallel. A
Kotlin/Native target runs its tests only on its own host OS, so Apple families
get several macOS jobs; their libraries compile on any host.

- `jvm` (COMMON_JVM): `build koverLog -Pkover` (Kover instruments only with `-Pkover`) — JVM tests, kover, Android
  lint, verifyBuildPolicy, dependencyGuard.
  Run Android descriptor tests on a device with the command in [CONTRIBUTING.md](../CONTRIBUTING.md).
  The Lint SARIF upload runs only if `build/lint-merged.sarif` exists.
- `codeql` (COMMON_JVM): compiles JVM and Android code with `--no-build-cache`
  for CodeQL, which extracts Kotlin only from compiles it sees: a compile
  restored from cache leaves it nothing and fails the job. CodeQL also refuses a Kotlin newer than it
  knows, so this job alone sets an older one in the catalog; after a Kotlin or `codeql-action` bump,
  raise that version to the newest CodeQL supports or delete the step. Prove the version from an empty
  `GRADLE_USER_HOME` ("Dirty-home trap" below).
- `api` (unfiltered): `apiCheck detektAll mergeDetektSarif` — the only job that
  checks klib ABI and lints every source set.
- `web`, `linux`, `mingw`, `macos`, `ios`, `tvos`, `watchos`: `allTests assemble
  -x jvmTest` for their family. `JVM` stays in every filter: the adapters have
  no Android target, so a one-target filter compiles their `commonMain` as
  platform code, which rejects `@JvmName`/`@JvmStatic` (`@OptionalExpectation`).
- `jdk8`, `jdk17`, `jdk25`: `jvmTest` on that JDK via `TEST_JDK` (read by
  fluxo-kmp-conf); Gradle itself runs on 21. 8 is the bytecode floor: only
  running there shows JDK 8 behaviour (e.g. a closed `Channels.newChannel`
  stream that silently drops writes) and catches JDK 9+ calls in tests.
- Every filtered job adds `-x klibApiCheck` (a filtered klib dump always
  differs).
- A filtered build skips some test tasks yet passes (Android host tests are
  SKIPPED under the family filters): check task outcomes, not the exit code.
- Build-script lookups of a source set or task must tolerate a filter that
  removes it (`matching { … }.configureEach`, never `named`).
- Every job that compiles Kotlin/Native code sets `konan: true`, including
  `api` (it compiles every klib for the ABI check). The cache key is the
  shard plus the catalog's `kotlin` version, never a catalog hash (any
  dependency bump would re-download every toolchain). Keys are per shard: a
  cache saves only on a key miss, so a shared key keeps whatever the first job
  saved and every other shard redoes its own part each run (macOS: ~20 s of
  `commonizeNativeDistribution` per module). No
  `restore-keys`: a prefix fallback would carry old Kotlin toolchains forward.
  Windows keeps them and the Gradle home on D: (`KONAN_DATA_DIR`,
  `GRADLE_USER_HOME`): extraction to C: is slow.
  `~/.konan` (Kotlin/Native toolchains) is restored at start and saved with
  `if: always()`: an actions/cache step saves only on success, so cold native
  jobs that time out would never warm it. Step and job timeouts only bound
  hangs.
- **Only one job per runner OS writes the setup-gradle cache (`cache-writer: true`).** A job
  that writes saves its own ~600 MB dependency entry whenever its dependency set changes; a
  writer per shard overflows the 10 GB repository quota, and GitHub then evicts every earlier
  entry (build cache, Gradle homes), so no run reuses another's. A new shard stays a reader. Its
  configuration cache and build cache travel in its own small `gradle-shard-<shard>` entry.
  Check `gh api repos/<o>/<r>/actions/caches` when CI slows: a near-full quota means eviction.
- **A reader's configuration cache hits only if every Gradle-home file it recorded comes
  back**, and a reader saves no Gradle home. A miss fails nothing; the `Build and check` step
  turns it into a "Configuration cache miss" warning on the run, naming the reason. A miss on
  a removed file means: carry that file's kind in the `Gradle shard state` paths (the comment
  there lists the kinds and why each goes missing). Never drop a carried path without a run
  free of those warnings: a path looks unneeded until the run that would miss without it.
  Changing those paths resets every shard entry, so judge on the second run, never the first.
- Modules need no workflow edit: every job runs root tasks.
- **macOS jobs use the JDK on the runner image (`JAVA_HOME_21_arm64`), never `setup-java`:** it does not
  find that JDK and downloads one per job, so every Apple job and the release fail whenever the Adoptium
  API is down. Linux and Windows images hold theirs where `setup-java` finds it.

## `/ff` recursion-guard (load-bearing)

A `/ff` land is a `git push` authored by `GITHUB_TOKEN`. GitHub suppresses
workflow triggers for `GITHUB_TOKEN`-authored pushes (recursion guard). That
silently breaks two pipelines after a `/ff` to `dev`:

1. **`publishSnapshot` does NOT fire.** To publish a snapshot, push `dev`
   with a real user/PAT, or dispatch the workflow manually — not via `/ff`.
2. **`dependency-submission.yml` does NOT fire** → dep-graph stays stale →
   lingering Security-tab alerts. After a `/ff` that should refresh deps:
   `gh workflow run dependency-submission.yml --ref dev`.

## `publishSnapshot` (in `build.yml`)

- Auto-fires on `dev` push when the catalog version ends `-SNAPSHOT`, gated
  `event==push && repo==fluxo-kt/fluxo-io && ref==default_branch`. A
  feature-branch push does **not** publish.
- `snapshotVersion` decides first, so a non-SNAPSHOT version skips the publishing job.
- Without the five publish secrets the publish steps **hard-fail** → false-red
  (secrets absent, not publish broken). If noisy, gate via a preflight
  `has_secrets` job — secrets are unreadable in a job-level `if:`. Do **not**
  paper over with `continue-on-error` (masks real publish failures).

- **Before pushing ANY change to a workflow or composite action, run it locally under `act` and read the outputs a later step consumes.** Running its script alone never exercises the action wiring (inputs, outputs, the caller's `if:`); a push is the only other test, paid with a CI round or a broken release. `act` needs a running Docker daemon (set `DOCKER_HOST` to its socket when it is not `/var/run/docker.sock`); bash-and-curl steps run on `-P <the job`s runs-on label>=buildpack-deps:bookworm-curl`. The fluxo-kmp-conf action at an unpushed `@dev` runs from its local checkout with `--local-repository fluxo-kt/fluxo-kmp-conf@dev=<path>`, so its push never has to come first. `act` and `actionlint` never apply this repo`s own policy, which judges workflow AND guide text; the pre-commit hook runs it on every commit (enable it per clone: root `AGENTS.md`). Name in the commit body each step run with faked secrets or OIDC.

## Release publication

- **Every Maven Central release spends a monthly budget shared by ALL of the maintainer's public projects: batch work into as few releases as possible, and put on Central only what a consumer resolves from there.** Sonatype counts files, megabytes and releases per calendar month per organization (fluxo and fluxo-io publish under one), and an organization over a limit after a grace period gets further releases refused (central.sonatype.org/publish/maven-central-publishing-limits). The Kotlin archive format (`kotlin.publicationFormat=KOTLIN_ARCHIVE` in `gradle.properties`) keeps a release small: one artifact per target would put about eight times the files on Central, over the monthly file threshold in one release. Each published file also brings a signature and two checksums. One upload counts as one release, however many modules it holds. Every artifact whose POM packaging is not `pom` MUST have a sources and a javadoc jar, but Central accepts a javadoc jar that holds only a README, so the documentation goes into the `-jvm` ones alone. Keep the `-kotlin-tooling-metadata.json` files: klibs.io lists a library only when it finds one. Going over a limit starts 30 days of grace, refusal comes only if still over when it ends, and the grace resets after two months under. Before a release, land every known fix for the published modules, and read the Usage Center (central.sonatype.com/publishing/usage) for the month; without a signed-in browser, read the dates in the `io/github/fluxo-kt/` listing on repo1.maven.org instead (it shows no other namespace of the organization). Cut files only on the Central upload (signature checksums are already excluded by Vanniktech); never strip what another repository's consumers read.
- **"Is this version already published?" comes ONLY from the shared `fluxo-kt/fluxo-kmp-conf/.github/actions/published-state` action** (retries rate limits, fails on an undecided answer); never add a probe here, fix it there. Every one-shot `curl` in CI carries `--retry 5 --retry-connrefused --retry-max-time 300` (a polling loop is its own retry): one unretried 429 from Maven Central once failed a whole release.

- **Releases and snapshots are published from Linux, NEVER a macOS runner:** GitHub sometimes has none free and then drops the job. Linux compiles every Apple library as long as neither this build nor a dependency module of it declares C interop (`cinterops`) or CocoaPods; adding either breaks that. Linux runs no Apple tests, so the tagged commit needs its Apple test jobs passed first: when GitHub drops one ("not acquired by Runner"), run the job's exact tasks on a Mac at that commit and read the number of tests in `build/test-results`: without that platform's simulator installed Kotlin skips every test and still exits 0.
- **Central Portal only.** S01/OSSRH and legacy host APIs are dead;
  workflows must use `publishToMavenCentral` with **manual Portal release**
  (`automaticRelease = false`). Do not call `publishAndReleaseToMavenCentral`. `central-deployment.yml` reads,
  publishes or drops the uploaded deployment without a Portal login.
- **A tag is not a release.** A version counts as released only once
  `repo1.maven.org` serves it; a tag whose release workflow fails publishes
  nothing. Docs must name only published versions.
- **Never re-add `jit` + `pack` (the well-known Linux-only Gradle build
  service).** It does not support KMP (`jitpack#3853`); this lib has
  Apple/Native targets → broken metadata-incomplete artifact. The
  repository ban must stay.
- **`useDokka = true`** applies Dokka only for non-SNAPSHOT publications in
  fluxo-kmp-conf. Verify release docs with a temporary non-SNAPSHOT version
  or release config; keep `dokka-base`/`templating-plugin` in verification
  metadata.

### Tag protection ruleset — load-bearing release prereq

`release.yml:60` hard-gates on `github.ref_protected != 'true'` before any
signing/publish step. Without a tag ruleset matching the pushed tag, the
workflow aborts at "Verify release version" with "Release tags must be
protected". This is the security boundary that prevents a write-access
holder from publishing via an unprotected ad-hoc tag — keep it.

Repo-level rulesets are free; org-level ones gate behind GitHub Team
(`gh api orgs/fluxo-kt/rulesets` returns 403). The minimal ruleset that
flips `ref_protected=true` for `v*` tags ships in `RELEASING.md`
Prerequisites. **Trap:** rulesets do not auto-exist on a fresh repo; an
agent pushing `v1.x.y` to a never-released repo will red the workflow on
the FIRST step. Inspect `gh api repos/<o>/<r>/rulesets` before tag-push.

### Signing — single subkey, key-id derived from key body

Workflows bind only `SIGNING_KEY` and `SIGNING_PASSWORD` (existing org
secrets), and pass them under those same names, NEVER as `ORG_GRADLE_PROJECT_signingInMemoryKey*`:
the stored key has escaped line breaks. fluxo-kmp-conf repairs it from either name, but when the
Gradle property is set, vanniktech then overwrites the repaired key with the raw one and signing
fails with "Could not read PGP secret key", after the tag is pushed. `signingInMemoryKeyId` is intentionally
**not** wired: the plugin auto-derives the signing subkey from the
imported in-memory key. **Trap (graceful):** if `SIGNING_KEY` carries
multiple signing subkeys, vanniktech may pick the wrong one — the publish
step reds with a clean error. Fallback: add the `_KeyId` env line back
plus a `SIGNING_KEY_ID` org secret (`gpg --list-secret-keys
--keyid-format=long`). Historical context: workflows previously referenced
non-existent `SIGNING_IN_MEMORY_KEY[_ID|_PASSWORD]` secrets, latent since
`b968333`; the rename + drop made the path runnable with zero new
secrets.

## `baselines.yml`

Regenerates baselines on a PR and pushes them onto its head: automatically for
Dependabot Gradle PRs (API dumps left out, so an ABI change from a dependency
still fails `apiCheck` for review), and on any same-repo PR when a maintainer
adds the `baseline-regen` label (API dumps included). Same design as fluxo's
workflow, whose header comment carries the security reasoning: `pull_request`
never `pull_request_target` (cache scope), the PR code runs with a read-only
token and hands back only a patch, and a job that runs no PR code accepts it
only when every path is a baseline file. Its push uses `GITHUB_TOKEN`, which
starts no workflow, so it dispatches Build, whose `dispatched-status` job
reports the result as the `Build (dispatched)` commit status. A new baseline
file kind needs both its diff path and the allowlist regex there.

## Dependabot proposes untagged re-publishes

Dependabot reads a registry's `<versions>` *list*, not `<latest>`/upstream
tags — it can suggest an artifact the maintainer never blessed. **Rule:**
before folding a dep/plugin bump, confirm a matching upstream tag/release
AND registry `<latest>`; else keep the endorsed version and close the PR.
Dep-verification checksums the bytes you declare, NOT "endorsed" — so this
review is the only gate. Reference case in memory: `com.osacky.doctor 0.12.1`
— no `v0.12.1` tag, Portal `<latest>` still 0.12.0, identical POM → re-cut.

## Dependency-submission graph

`DEPENDENCY_GRAPH_INCLUDE_CONFIGURATIONS=".*(Compile|Runtime)Classpath"`
(full-string `String.matches`) is an **allowlist**, not a denylist. It ships
only consumer-facing resolved classpaths. The earlier denylist
`^(?!(classpath)).*` failed because project-qualified names like
`:classpath` don't start with the literal, leaking AGP/protobuf/bouncycastle
build tooling → phantom `security_update_dependency_not_found` Dependabot
jobs. Excluding build tooling from the *consumer* graph is **accurate**
(consumers never see it), not vuln-hiding.

**Only this job sets `ALLOW_LENIENT_CI_VERIFICATION`.** The submission action always passes
`-Dorg.gradle.dependency.verification=off`, because it injects a graph plugin the metadata does
not pin, and fluxo-kmp-conf fails a CI build that does not verify strictly. NEVER set it on a job
that builds, tests or publishes: that job would accept unpinned artifacts.

### Zombie maven alerts

The pre-#29 `setup-gradle` auto-graph submitted a `settings.gradle.kts`
manifest (buildscript classpath incl. tooling) under a *different
correlator* than the live submitter. GitHub keeps the last snapshot per
correlator indefinitely, never auto-evicts a stopped producer, and exposes
**no API to read a submitted snapshot's correlator** (SBOM + legacy GraphQL
are blind to submitted snapshots) — a targeted empty-snapshot eviction
can't reach the orphan, so **dismiss `not_used`** (build tooling, never
shipped). New orphans are structurally prevented (auto-graph off via
`GITHUB_DEPENDENCY_GRAPH_ENABLED: false` + single stable-correlator
submitter). Diagnose via the submitted-run artifact (ground truth, not the
cached SBOM) + `gh api …/dependabot/alerts --jq '…manifest_path…'`.

### `.kotlin-js-store/yarn.lock` npm alerts (benign, persistent)

GitHub auto-detects the lockfile for security advisories — no per-path
graph exclusion exists (inherent limit). Any flagged npm transitives are
Kotlin/JS **dev-toolchain** deps, never shipped. If jobs get noisy, the
only lever is an `npm` ecosystem block in `dependabot.yml` scoped to
`/.kotlin-js-store` with a catch-all `ignore`. The PR-time
`dependency-review` gate sees the same lockfile and fails only on **added**
vulnerable deps; GitHub scopes every yarn.lock entry as `runtime` (mocha,
typescript included), so `fail-on-scopes` can't filter them. Waive a proven
dev-toolchain advisory per-GHSA via `allow-ghsas` (keeps low+ strictness
for shipped JVM/actions deps) rather than blanket-raising
`fail-on-severity`. Verify scope/manifest with the dependency-graph compare
API (`gh api repos/<o>/<r>/dependency-graph/compare/<base>...<head>`).

Regenerate the lockfile via `./gradlew kotlinUpgradeYarnLock` (run by
`./updateBaseline`); do not hand-edit other `.kotlin-js-store/` files.

## Action pins rot

- Every remote action needs a 40-char SHA + `# vX.Y.Z` comment
  (policy-enforced). When bumping a major, verify Node-runtime compat
  (e.g. `actions/github-script` v7/Node20 → v9/Node24).
- **Transitive rot is real:** a pinned action whose own deps are unpinned
  can break later. `actionlint v1.0.3` crashed `ERR_PACKAGE_PATH_NOT_EXPORTED`
  via an unpinned transitive `@actions/tool-cache` under
  `actions/github-script@v7`.
- **`setup-gradle` is special** — its allowed SHA is the hardcoded
  `SETUP_GRADLE_PINNED_REF` constant in `scripts/VerifyBuildPolicy.java`.
  Bumping the workflow pin requires editing that constant in the same
  change.

## `harden-runner` `egress-policy: block`

Any host an action **transitively** reaches must be listed, and GitHub
migrates those hosts. The actionlint job downloads its binary via
`@actions/tool-cache` from a release asset `browser_download_url`, which
302-redirects off `github.com` to **`release-assets.githubusercontent.com`**
(current asset host, replacing legacy `objects.githubusercontent.com` —
keep both listed). Cache-hit runs (push) hide the gap; cache-miss (PR) reds
with `ECONNREFUSED`. Re-derive the real host for any release download:
`curl -sIL <browser_download_url> | grep -i ^location`. Don't reverse-DNS
the blocked IP — harden-runner reports the destination IP, not the
hostname. Never "fix" this by downgrading `block`→`audit` (disables
blocking).

## Verification metadata (`gradle/verification-metadata.xml`)

Regenerated by `./updateBaseline`; dep or plugin updates **must** refresh
it with the dependency change.

### PGP keyring committed, not keyserver-fetched

`updateBaseline` passes `--export-keys`, writing
`gradle/verification-keyring.keys` (ASCII, tracked, reviewable; the binary
`.gpg` is gitignored). CI verifies signatures against this local keyring —
never public keyservers.

**Dirty-home trap:** a green local `./gradlew check` does NOT prove CI will
pass. Verification fires only when an artifact *enters* a
`GRADLE_USER_HOME` (download time), so a populated home silently passes
artifacts CI would reject; a warm daemon and a stored config-cache entry
further skip re-resolution. Three masking layers → the ONLY faithful local
repro is a **fresh empty `GRADLE_USER_HOME`** (copy in `wrapper/` to skip
the distro download, leave `modules-2` empty) run with `--no-daemon` and
cleared `.gradle/configuration-cache`. The same trap hides missing keys:
without the committed keyring CI must fetch every `<trusted-key>` from
flaky keyservers and reds on most buildscript-classpath artifacts. Keep
keyservers **enabled** (no `<key-servers enabled="false"/>`): the keyring
satisfies verify-time, and the fallback is what lets `--refresh-keys` fetch
material for newly-added deps — disabling it would break the regen writer
path. After a dep change, re-run `./updateBaseline` and confirm every
metadata `<trusted-key>` id has matching key material in the keyring before
pushing.

### A key must never be both ignored and trusted

`artifact was signed but all keys were ignored` + `checksum is missing`
for a key whose full fingerprint has a `<trusted-key>` entry means an
`<ignored-key>` for the same key. `./updateBaseline`'s writer can add both in
one run (a keyserver lookup of the short id fails while the keyring holds the
key); it then records no checksum, and the reader applies the ignore first
and fails. `./updateBaseline` drops such entries after its last write. One that
still appears means an edit outside the script: delete the `<ignored-key>` whose id
is the suffix of a `trusted-key` id or `pgp value` present in
`gradle/verification-keyring.keys`, then prove it from an empty
`GRADLE_USER_HOME` (above); never add a checksum by hand to paper over it.

### Trust-by-coordinate vs. checksum (general rule)

**Verify shipped/library artifacts by checksum; trust non-shipped build
infrastructure (BOM/parent POMs + toolchain binaries) by coordinate.**

- `junit-bom`, `kotlinx-coroutines-bom`, `jackson-base` (Jackson parent
  POM): BOM/parent metadata POMs the CC path drags onto the buildscript
  classpath at versions `updateBaseline` (forced `--no-CC`) never resolves
  → `checksum is missing from verification metadata` for a `.pom` on the
  Plugin Portal. Per-version `<component>` entries are fragile —
  coroutines-bom had 1.7.3/1.9.0/1.11.0 yet CI pulled 1.8.0 → red. Trust
  by coordinate (`<trusted-artifacts>`).
- Toolchain binaries (`org.nodejs:node`, `com.github.webassembly:binaryen`):
  platform-multiplied + version-churned, so `updateBaseline` captures only
  the runner's own variant. Trust by coordinate too — non-shipped build
  infra from official immutable sources.

Code JARs stay **checksum-verified**.

### `updateBaseline` script gotchas

- Uses an isolated `.gradle/update-baseline` Gradle user home when
  `GRADLE_USER_HOME` is unset. Reason: the shared global daemon registry
  can receive stop signals from other worktrees and kill long baseline
  runs.
- Forces `--no-CC` to write metadata. Versions only resolved under
  config-cache instrumentation (CI path) are unreachable to the write-pass
  → some transitives (lincheck-on-bump, parent POMs) need a primed cache
  before `./updateBaseline` can capture them.
- Its `publishToMavenLocal` only resolves publication dependencies; with no
  signing key (`baselines.yml` has no signing secrets) fluxo-kmp-conf signs
  nothing, so the build is unsigned. It goes to `build/update-baseline-m2`
  (`-Dmaven.repo.local`), never the real `~/.m2` that other projects'
  `mavenLocal()` resolves.

## Repository policy enforcement

`verifyBuildPolicy` enforces non-negotiable build/security invariants
including pinned actions/runners, Central Portal, TS API checks, and Dokka.
**Threat model is accidental-regression, not anti-malicious:** it scans
text for required/forbidden literals, so it is bypassable by string concat
and asserts literal *presence*, not effective value (both `useDokka = true`
and a later `= false` present would pass). Don't mistake it for
tamper-proof; don't gold-plate it either. **It scans tracked docs too**
(incl. `AGENTS.md` / `CLAUDE.md`), so never write a forbidden literal
verbatim in Markdown — name the referenced service descriptively; a bare
URL occurrence reds the gate.

## Pointers

- Library architecture, RAD recipe, Java surface → root `AGENTS.md`
- Release flow → `../RELEASING.md`
- Security policy / vuln reporting → `../SECURITY.md`
- Commit + PR rules → `../CONTRIBUTING.md`
