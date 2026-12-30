#!/usr/bin/env bash
# Build the patched NSH v0.11.0 Android Java runtime (classes.dex) from the
# pinned fork sources in vendor/nsh, with patches 0001 to 0010 applied.
# Mirrors crates/xtask/src/android.rs java(): javac --release 17, jar, d8.
# androidx.webkit 1.12.1 classes are merged into the same dex because the
# fork's ProfileBinding.java uses androidx.webkit at run time. The output
# layout matches NSH_RUNTIME (android/release/classes.dex) so the pinned
# v0.11.0 CLI packages the patched runtime instead of its prebuilt one.
#
# Usage: harness-spike4/tools/build-android-runtime.sh [output-root]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT="${1:-$ROOT/results/android-runtime}"
VENDOR="$ROOT/vendor/nsh"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
export ANDROID_HOME
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"

WEBKIT_VERSION="1.12.1"
WEBKIT_AAR_URL="https://dl.google.com/dl/android/maven2/androidx/webkit/webkit/${WEBKIT_VERSION}/webkit-${WEBKIT_VERSION}.aar"
WEBKIT_AAR_SHA256="18a0a51ad129e0c8563f031d46c8a7e61169f56ae84e562a0d75686941262111"

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/javac" ]; then
  JAVAC="javac"
  JAR="jar"
else
  JAVAC="$JAVA_HOME/bin/javac"
  JAR="$JAVA_HOME/bin/jar"
fi

if [ ! -f "$ANDROID_JAR" ]; then
  echo "Android platform android-35 not found at $ANDROID_JAR" >&2
  exit 1
fi
D8=""
if [ -d "$ANDROID_HOME/build-tools" ]; then
  for version in $(ls -1 "$ANDROID_HOME/build-tools" | sort -V); do
    candidate="$ANDROID_HOME/build-tools/$version/d8"
    if [ -x "$candidate" ]; then
      D8="$candidate"
    fi
  done
fi
if [ -z "$D8" ]; then
  echo "d8 not found under $ANDROID_HOME/build-tools" >&2
  exit 1
fi
echo "Using javac=$JAVAC d8=$D8 android.jar=$ANDROID_JAR"

# Fail closed unless the patched fork was materialized by tools/setup-nsh.sh.
if [ ! -f "$VENDOR/crates/nsh-platform-android/java/com/longbridge/nsh/ProfileBinding.java" ]; then
  echo "vendor/nsh is missing ProfileBinding.java: run tools/setup-nsh.sh first" >&2
  exit 1
fi
if [ ! -f "$VENDOR/crates/nsh-platform-android/java/com/longbridge/nsh/ProfilePermissions.java" ]; then
  echo "vendor/nsh is missing ProfilePermissions.java: run tools/setup-nsh.sh first" >&2
  exit 1
fi
if ! grep -q 'ProfileBinding.applyProfile' "$VENDOR/crates/nsh-platform-android/java/com/longbridge/nsh/WebBox.java"; then
  echo "patched WebBox.java does not call ProfileBinding.applyProfile" >&2
  exit 1
fi
if grep -q 'addJavascriptInterface' "$VENDOR/crates/nsh-platform-android/java/com/longbridge/nsh/WebBox.java"; then
  echo "NSH Android page bridge was not removed by patch 0007" >&2
  exit 1
fi
if ! grep -q 'profile_name.as_deref' "$VENDOR/crates/nsh-platform-android/src/encode.rs"; then
  echo "patched encode.rs does not encode profile_name: run tools/setup-nsh.sh first" >&2
  exit 1
fi
if ! grep -q 'prepareProcess' "$VENDOR/crates/nsh-platform-android/java/com/longbridge/nsh/AppActivity.java"; then
  echo "patched AppActivity.java does not call ProfileBinding.prepareProcess" >&2
  exit 1
fi
if ! grep -q 'setDataDirectorySuffix' "$VENDOR/crates/nsh-platform-android/java/com/longbridge/nsh/ProfileBinding.java"; then
  echo "patched ProfileBinding.java does not expose the restart-mode suffix" >&2
  exit 1
fi
if ! grep -q 'processPendingProfileDeletes' "$VENDOR/crates/nsh-platform-android/java/com/longbridge/nsh/ProfileBinding.java"; then
  echo "patched ProfileBinding.java does not drain queued deletes" >&2
  exit 1
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

CACHE="${ANDROID_RUNTIME_CACHE:-$HOME/.cache/strophe-android-runtime}"
mkdir -p "$CACHE"
AAR="$CACHE/webkit-${WEBKIT_VERSION}.aar"
if [ ! -f "$AAR" ] || ! echo "${WEBKIT_AAR_SHA256}  $AAR" | sha256sum -c - >/dev/null 2>&1; then
  echo "Downloading androidx.webkit ${WEBKIT_VERSION} AAR"
  curl -fsSL "$WEBKIT_AAR_URL" -o "$AAR.tmp"
  echo "${WEBKIT_AAR_SHA256}  $AAR.tmp" | sha256sum -c -
  mv "$AAR.tmp" "$AAR"
fi
mkdir -p "$WORK/webkit"
unzip -q "$AAR" classes.jar -d "$WORK/webkit"
test -f "$WORK/webkit/classes.jar"

# Compile the patched NSH Android Java runtime against the SDK and webkit.
find "$VENDOR/crates/nsh-platform-android/java" -type f -name '*.java' | sort > "$WORK/sources.txt"
mkdir -p "$WORK/classes"
"$JAVAC" --release 17 -Xlint:-options -encoding UTF-8 \
  -classpath "$ANDROID_JAR:$WORK/webkit/classes.jar" \
  -d "$WORK/classes" @"$WORK/sources.txt"
"$JAR" cf "$WORK/runtime-classes.jar" -C "$WORK/classes" .

# Prove the fork's patched Java classes compiled into the jar.
"$JAR" tf "$WORK/runtime-classes.jar" > "$WORK/classes-list.txt"
grep -qx 'com/longbridge/nsh/ProfileBinding.class' "$WORK/classes-list.txt"
grep -qx 'com/longbridge/nsh/ProfilePermissions.class' "$WORK/classes-list.txt"
unzip -p "$WORK/runtime-classes.jar" com/longbridge/nsh/WebBox.class > "$WORK/WebBox.class"
grep -aq 'ProfileBinding' "$WORK/WebBox.class"
unzip -p "$WORK/runtime-classes.jar" com/longbridge/nsh/ProfileBinding.class > "$WORK/ProfileBinding.class"
grep -aq 'read-back mismatch' "$WORK/ProfileBinding.class"
grep -aq 'setDataDirectorySuffix' "$WORK/ProfileBinding.class"
grep -aq 'queueProfileDelete' "$WORK/ProfileBinding.class"
unzip -p "$WORK/runtime-classes.jar" com/longbridge/nsh/AppActivity.class > "$WORK/AppActivity.class"
grep -aq 'prepareProcess' "$WORK/AppActivity.class"

# One classes.dex: the runtime classes followed by androidx.webkit classes.
# Package runtime code assumes one runtime dex when app libraries are used.
mkdir -p "$WORK/dex"
"$D8" --min-api 26 --lib "$ANDROID_JAR" --output "$WORK/dex" \
  "$WORK/runtime-classes.jar" "$WORK/webkit/classes.jar"
test -f "$WORK/dex/classes.dex"
if [ -f "$WORK/dex/classes2.dex" ]; then
  echo "runtime dex exceeded one dex file; NSH package cannot combine it with app libraries" >&2
  exit 1
fi
grep -aq 'Lcom/longbridge/nsh/ProfileBinding;' "$WORK/dex/classes.dex"
grep -aq 'Landroidx/webkit/ProfileStore;' "$WORK/dex/classes.dex"

mkdir -p "$OUT/android/release"
cp "$WORK/dex/classes.dex" "$OUT/android/release/classes.dex"
cp "$WORK/runtime-classes.jar" "$OUT/runtime-classes.jar"
cp "$WORK/webkit/classes.jar" "$OUT/androidx-webkit-classes.jar"

echo "Patched Android runtime ready at $OUT/android/release/classes.dex"
ls -l "$OUT/android/release/classes.dex" "$OUT/runtime-classes.jar" "$OUT/androidx-webkit-classes.jar"
