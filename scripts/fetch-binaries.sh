#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$REPO_ROOT"

DEST_DIR="app/src/main/jniLibs/arm64-v8a"
ASSETS_DIR="app/src/main/assets"
mkdir -p "$DEST_DIR" "$ASSETS_DIR"

# Remove any legacy glibc libraries and stale baked-in engine from jniLibs
rm -f "$DEST_DIR"/libld_glibc.so "$DEST_DIR"/libglibc_*.so "$DEST_DIR"/libagy_engine.so

echo "==> Staging CA bundle..."
if [ -f "tools/cacert.pem" ]; then
    cp -f "tools/cacert.pem" "$ASSETS_DIR/cacert.pem"
fi

echo "==> Staging PRoot and Loader binaries (ARM64)..."
if [ -f "tools/proot-arm64.tar.gz" ]; then
    echo "Extracting tools/proot-arm64.tar.gz..."
    tar -xzf "tools/proot-arm64.tar.gz" -C "$DEST_DIR"
    chmod 0755 "$DEST_DIR"/libproot*.so
else
    PROOT_BASE_URL="https://raw.githubusercontent.com/GlobalTechInfo/RedTerm/main/app/src/main/jniLibs/arm64-v8a"
    for bin in libproot.so libproot-loader.so libproot-loader32.so; do
        if [ -f "tools/$bin" ]; then
            cp -f "tools/$bin" "$DEST_DIR/$bin"
        else
            echo "Fetching $bin from upstream..."
            curl -fsSL --retry 3 --retry-delay 2 "$PROOT_BASE_URL/$bin" -o "$DEST_DIR/$bin"
        fi
        chmod 0755 "$DEST_DIR/$bin"
    done
fi

echo "✅ All native binaries successfully prepared:"
ls -lh "$DEST_DIR"
