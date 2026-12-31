#!/usr/bin/env bash
set -euo pipefail

SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="${CRYPDRIVE_LINUX_BUILD_DIR:-/tmp/crypdrive-build}"
OUT_DIR="${CRYPDRIVE_OUT_DIR:-$SRC_DIR/dist}"

echo "[CrypDrive] Syncing sources from $SRC_DIR -> $BUILD_DIR"
mkdir -p "$BUILD_DIR"
rm -rf "$BUILD_DIR"/*
tar -C "$SRC_DIR" \
  --exclude='.git' \
  --exclude='.gradle' \
  --exclude='.kotlin' \
  --exclude='local.properties' \
  --exclude='build' \
  --exclude='shared/build' \
  --exclude='desktopApp/build' \
  --exclude='androidApp/build' \
  -cf - . | tar -C "$BUILD_DIR" -xf -

cd "$BUILD_DIR"
sed -i 's/\r$//' gradlew gradle/wrapper/gradle-wrapper.properties
chmod +x gradlew

if [ -d /usr/lib/jvm/java-21-openjdk-amd64 ]; then
  export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
  export PATH="$JAVA_HOME/bin:$PATH"
fi

echo "[CrypDrive] Using Java:"
java -version

echo "[CrypDrive] Running :shared:jvmTest and :desktopApp:packageDeb..."
./gradlew :shared:jvmTest :desktopApp:packageDeb --no-daemon

DEB_SRC_DIR="$BUILD_DIR/desktopApp/build/compose/binaries/main/deb"
echo "[CrypDrive] Built .deb artifacts:"
ls -lh "$DEB_SRC_DIR"

if [ -d "$OUT_DIR" ]; then
  cp -f "$DEB_SRC_DIR"/*.deb "$OUT_DIR"/
  echo "[CrypDrive] Copied .deb to $OUT_DIR"
  ls -lh "$OUT_DIR"
fi
