#!/bin/sh
# Regenerate android/src/main/resources/dbhome.tar from the weaverdb submodule.
#
# Builds the host tools (initdb, weaverdb) with the Android block size, runs
# initdb into a fresh data directory and tars it. The engine commit is written
# to dbhome/WEAVER_ENGINE so the build and DBHome can tell which engine made it.
#
# Needs a host C toolchain, CMake 4.2.1+, bison, flex and a JDK (for JNI headers).
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
SRC="$ROOT/weaverdb"
BUILD="${BUILD_DIR:-$ROOT/build/dbhome-host}"
OUT="$ROOT/android/src/main/resources/dbhome.tar"
# Must match the Android build: weaver/src/CMakeLists.txt uses BLCKSZ 4096 when ANDROID.
BLCKSZ=4096

COMMIT=$(git -C "$SRC" rev-parse HEAD)

cmake -S "$SRC" -B "$BUILD" -DBLCKSZ=$BLCKSZ
cmake --build "$BUILD" -j "$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)" \
    --target initdb weaverdb weaver_id weaver_version

cd "$BUILD"
rm -rf dbhome
weaver/bin/initdb -a "$BUILD/dbhome"
echo "build info block size $BLCKSZ" > dbhome/buildinfo.txt
echo "$COMMIT" > dbhome/WEAVER_ENGINE
tar --format=ustar --owner=0 --group=0 --numeric-owner -cf "$OUT" dbhome
rm -rf dbhome
echo "wrote $OUT for weaverdb $COMMIT"
