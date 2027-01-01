#!/usr/bin/env bash
set -euo pipefail

SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_ROOT="${CRYPDRIVE_LINUX_BUILD_DIR:-/tmp/crypdrive-build}"
OUT_DIR="${CRYPDRIVE_OUT_DIR:-$SRC_DIR/dist}"
mkdir -p "$BUILD_ROOT" "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"
BUILD_DIR="$(mktemp -d "$BUILD_ROOT/run.XXXXXXXX")"
BUILD_DIR="$(cd "$BUILD_DIR" && pwd)"

echo "[CrypDrive] Syncing sources from $SRC_DIR -> $BUILD_DIR"
tar -C "$SRC_DIR" \
  --exclude='.git' \
  --exclude='.gradle' \
  --exclude='.kotlin' \
  --exclude='local.properties' \
  --exclude='dist' \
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
# The Linux session store needs the Secret Service CLI on the installed system.
for package in "$DEB_SRC_DIR"/*.deb; do
  stage="$(mktemp -d "$BUILD_DIR/pack.XXXXXXXX")"
  dpkg-deb -R "$package" "$stage"
  control="$stage/DEBIAN/control"
  if grep -q '^Depends:' "$control"; then
    sed -i 's/^Depends: /Depends: libsecret-tools, /' "$control"
  else
    echo 'Depends: libsecret-tools' >> "$control"
  fi
  dpkg-deb --root-owner-group --build "$stage" "$package"
done
echo "[CrypDrive] Built .deb artifacts:"
ls -lh "$DEB_SRC_DIR"

cp -f "$DEB_SRC_DIR"/*.deb "$OUT_DIR"/
echo "[CrypDrive] Copied .deb to $OUT_DIR"
ls -lh "$OUT_DIR"
cd "$SRC_DIR"
if [[ "$BUILD_DIR" == */run.???????? ]]; then
  rm -rf -- "$BUILD_DIR"
fi
