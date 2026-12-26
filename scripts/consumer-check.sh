#!/bin/sh
# Proves the published consumer floor: a consumer on the oldest Kotlin able to read this build's
# klibs (the library compiler's major.minor.0; see compat/consumer/build.gradle.kts) resolves,
# compiles, links and runs fluxo-io-rad on every target it builds, the published metadata
# names no pre-release (Beta/RC) dependency, and a plain Java project works through Maven.
set -eu
cd "$(dirname "$0")/.."

# Linking the macOS consumer needs a full Xcode. Without one Kotlin/Native reports "Failed to build
# cache for …fluxo-io-rad….klib", which reads as a broken library.
if [ "$(uname)" = Darwin ] && ! xcrun xcodebuild -version >/dev/null 2>&1; then
  echo "consumer-check: no Xcode selected; set DEVELOPER_DIR=/Applications/<Xcode>.app/Contents/Developer" >&2
  exit 1
fi

catalog() { awk -F ' *= *' -v k="$1" '$1 == k { gsub(/"/, "", $2); print $2; exit }' gradle/libs.versions.toml; }
version="$(catalog version)"
kotlin="$(catalog kotlin)"
test -n "$version" && test -n "$kotlin"
# A pre-release compiler has no older release of its own minor, so it is its own floor.
case "$kotlin" in
  *-*) floor="$kotlin" ;;
  *) floor="${kotlin%.*}.0" ;;
esac

# A fresh repository makes a missing artifact fail even if another run published its version.
# The consumer also needs fresh Kotlin incremental state when the same version changes.
scratch=$(mktemp -d "${TMPDIR:-/tmp}/fluxo-io-consumer.XXXXXX")
trap 'rm -rf "$scratch"' EXIT
local_m2="$scratch/m2"
./gradlew publishToMavenLocal --no-configuration-cache "-Dmaven.repo.local=$local_m2" "$@"

repo="$local_m2/io/github/fluxo-kt"
metadata="$repo/fluxo-io-rad/$version/fluxo-io-rad-$version.module"
if [ ! -f "$metadata" ]; then
  echo "consumer-check: publishToMavenLocal did not produce $metadata" >&2
  exit 1
fi
# A pre-release coordinate in published metadata would force consumers onto a Beta/RC
# toolchain library; Kotlin-built klibs otherwise stay consumable by the floor compiler.
# Dependency versions are rich objects ("version": {"requires": "…"}), so every key is matched.
if grep -rEn --include='*.module' '"(version|requires|strictly|prefers)": *"[^"]*-(Beta|RC|dev|M)[0-9]*"' "$repo"; then
  echo "consumer-check: published metadata references a pre-release dependency" >&2
  exit 1
else
  code=$?
  [ "$code" -eq 1 ] || exit "$code"
fi

# Support for other libraries is optional, so the core may bring only the Kotlin standard library along. Read what
# is published: Dependency Guard sees no Native classpath, and a compiler plugin can add a dependency by itself.
if grep -En '"module": *"' "$repo"/fluxo-io-rad/*/*.module "$repo"/fluxo-io-rad-jvm/*/*.module "$repo"/fluxo-io-rad-android/*/*.module |
  grep -Ev '"(kotlin-stdlib|kotlin-dom-api-compat|fluxo-io-bom|fluxo-io-rad(-jvm|-android)?)"'; then
  echo "consumer-check: the core brings another library along; move that support to its own module" >&2
  exit 1
fi

consumer="$scratch/consumer"
mkdir "$consumer"
cp -R compat/consumer/build.gradle.kts compat/consumer/settings.gradle.kts compat/consumer/gradle.properties \
  compat/consumer/src "$consumer"
# The yarn lock store is bookkeeping for a committed lock file; this throwaway consumer has none.
./gradlew -p "$consumer" check -x kotlinStoreYarnLock "-Dmaven.repo.local=$local_m2" -PfluxoIoVersion="$version" -PconsumerKotlin="$floor"

# The image runs Java 8, the library's floor. The project and repository travel through stdin
# because Docker cannot mount every scratch directory (a macOS RAM disk, for one).
maven="$scratch/maven"
cp -R compat/maven "$maven"
mkdir -p "$maven/repo/io/github"
cp -R "$repo" "$maven/repo/io/github/"
COPYFILE_DISABLE=1 tar -C "$maven" -cf "$scratch/maven.tar" .
docker run --rm -i maven:3-eclipse-temurin-8 sh -c '
  mkdir /consumer && cd /consumer && tar xf - &&
  mvn -q -B -Dmaven.repo.local=/consumer/repo "-DfluxoIoVersion=$1" compile \
    org.codehaus.mojo:exec-maven-plugin:3.6.3:java -Dexec.mainClass=MavenConsumer' \
  sh "$version" < "$scratch/maven.tar"
