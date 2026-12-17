#!/bin/sh
# Check the built AAR and APKs support 16 KB pages (required by Google Play for
# app updates from Feb 1, 2027): every LOAD segment of every .so must be aligned
# to at least 16 KB, and APKs must pass zipalign -P 16.
#
# Usage: scripts/check-16kb.sh  (after ./gradlew build)
# Needs readelf (binutils or the NDK's llvm-readelf) and ANDROID_HOME or
# ANDROID_SDK_ROOT pointing at an SDK with build-tools installed.
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
READELF=${READELF:-readelf}
ZIPALIGN=${ZIPALIGN:-$(ls -d "$SDK"/build-tools/*/zipalign 2>/dev/null | sort -V | tail -1)}
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
fail=0

check_so() {
    # Align is the last column of each LOAD line, in hex.
    for align in $("$READELF" -lW "$1" | awk '$1 == "LOAD" { print $NF }'); do
        if [ $((align)) -lt 16384 ]; then
            echo "FAIL $2: LOAD segment aligned to $align"
            fail=1
            return
        fi
    done
    echo "ok   $2"
}

found=0
for aar in "$ROOT"/android/build/outputs/aar/*.aar; do
    [ -f "$aar" ] || continue
    d="$TMP/$(basename "$aar")"
    mkdir -p "$d"
    unzip -q "$aar" 'jni/*' -d "$d"
    for so in "$d"/jni/*/*.so; do
        check_so "$so" "$(basename "$aar"):${so#"$d"/}"
        found=1
    done
done

for apk in "$ROOT"/example/build/outputs/apk/*/*.apk; do
    [ -f "$apk" ] || continue
    d="$TMP/$(basename "$apk")"
    mkdir -p "$d"
    unzip -q "$apk" 'lib/*' -d "$d"
    for so in "$d"/lib/*/*.so; do
        check_so "$so" "$(basename "$apk"):${so#"$d"/}"
        found=1
    done
    if [ -z "$ZIPALIGN" ]; then
        echo "FAIL zipalign not found (set ANDROID_HOME or ZIPALIGN)"
        fail=1
    elif "$ZIPALIGN" -c -P 16 4 "$apk"; then
        echo "ok   $(basename "$apk"): zipalign -c -P 16"
    else
        echo "FAIL $(basename "$apk"): zipalign -c -P 16"
        fail=1
    fi
done

if [ "$found" -eq 0 ]; then
    echo "FAIL no native libraries found; run ./gradlew build first"
    fail=1
fi
exit $fail
