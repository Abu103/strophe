#!/usr/bin/env bash
# Compile the Spike 4 packaged-APK ProbeActivity against the SDK android.jar,
# the patched runtime classes.jar and androidx.webkit classes.jar, and place
# the resulting jar where harness-spike4/app/nsh.json lists it as a library.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RUNTIME_OUT="${1:?usage: build_probe_lib.sh <runtime-out> [app-libs-out]}"
APP_LIBS="${2:-$ROOT/harness-spike4/app/android/libs}"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/javac" ]; then
  JAVAC="javac"
  JAR="jar"
else
  JAVAC="$JAVA_HOME/bin/javac"
  JAR="$JAVA_HOME/bin/jar"
fi

test -f "$ANDROID_JAR"
test -f "$RUNTIME_OUT/runtime-classes.jar"
test -f "$RUNTIME_OUT/androidx-webkit-classes.jar"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/classes"
"$JAVAC" --release 17 -Xlint:-options -encoding UTF-8 \
  -classpath "$ANDROID_JAR:$RUNTIME_OUT/runtime-classes.jar:$RUNTIME_OUT/androidx-webkit-classes.jar" \
  -d "$WORK/classes" \
  "$ROOT/harness-spike4/probe/src/org/strophe/spike4/ProbeActivity.java"
mkdir -p "$APP_LIBS"
"$JAR" cfM "$APP_LIBS/spike4-probe.jar" -C "$WORK/classes" .
"$JAR" tf "$APP_LIBS/spike4-probe.jar" > "$WORK/jar-list.txt"
grep -qx 'org/strophe/spike4/ProbeActivity.class' "$WORK/jar-list.txt"
echo "Spike 4 probe library ready at $APP_LIBS/spike4-probe.jar"
ls -l "$APP_LIBS/spike4-probe.jar"
