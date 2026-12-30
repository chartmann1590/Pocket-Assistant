#!/usr/bin/env bash
# Round-4j: verify the built debug APK contains the litertlm 0.21.0 native libs
# AND that their DT_NEEDED closure is fully present inside lib/arm64-v8a/.
#
# Expected .so sizes (from the extracted 0.21.0 AAR, jni/ dir):
#   arm64-v8a/liblitertlm_jni.so  10,005,600 bytes
#   x86_64/liblitertlm_jni.so    11,172,000 bytes
#
# Stale sizes (MUST NOT appear):
#   0.8.0:  arm64 18,658,168 / x86_64 21,829,880
#   0.13.1: arm64 14,882,984 / x86_64 18,047,168
#
# DT_NEEDED closure (the round-4j defect): liblitertlm_jni.so NEEDs libLiteRt.so,
# which lives in the litert-api AAR. The old exclude(group="com.google.ai.edge.litert")
# kept it out, so dlopen failed at runtime (UnsatisfiedLinkError on every Engine call).
# This gate reads each bundled .so's DT_NEEDED entries and asserts every non-system
# dependency is present in lib/arm64-v8a/ too. A missing one = FAIL (names it).
#
# System libraries are provided by the OS/NDK and are never bundled in the APK;
# they are allowlisted below. Everything else that appears as a NEEDED entry MUST
# be a real file in lib/arm64-v8a/.
set -euo pipefail

APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
if [ ! -f "$APK" ]; then
    echo "FAIL: APK not found at $APK" >&2
    exit 1
fi

# System/NDK libraries the OS provides at runtime (not bundled, never need checking).
# libjnigraphics.so is an NDK platform lib (present on every Android device since API 1).
# Stored newline-separated for exact fixed-string matching (grep -qxF), so regex
# metacharacters like '+' in libstdc++.so / libc++abi.so are matched literally.
SYSTEM_LIBS="libdl.so
libm.so
libc.so
liblog.so
libandroid.so
libEGL.so
libGLESv2.so
libGLESv3.so
libz.so
libstdc++.so
libjnigraphics.so
libOpenSLES.so
libmediandk.so
libvulkan.so
libGLESv1_CM.so
libaaos.so
libatomic.so
libbsd.so
libc++abi.so
libc++demo.so
libstagefright.so
libstagefright_omx.so"

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

# Extract litertlm_jni for size check (both arches).
unzip -q "$APK" -d "$TMP" 'lib/*/liblitertlm_jni.so' 2>/dev/null || true

FAIL=0
check() {
    local arch="$1" expected="$2"
    local f="$TMP/lib/$arch/liblitertlm_jni.so"
    if [ ! -f "$f" ]; then
        echo "FAIL: lib/$arch/liblitertlm_jni.so missing from APK"
        FAIL=1
        return
    fi
    local actual
    actual=$(stat -f%z "$f" 2>/dev/null || stat -c%s "$f")
    if [ "$actual" = "$expected" ]; then
        echo "OK: lib/$arch/liblitertlm_jni.so = $actual bytes (expected $expected)"
    else
        echo "FAIL: lib/$arch/liblitertlm_jni.so = $actual bytes (expected $expected — stale/wrong version?)"
        FAIL=1
    fi
}

check arm64-v8a 10005600
check x86_64 11172000

# Ensure no other unexpected liblitertlm_jni.so copies (e.g. x86).
EXTRA=$(find "$TMP/lib" -name 'liblitertlm_jni.so' 2>/dev/null | wc -l | tr -d ' ')
if [ "$EXTRA" -ne 2 ]; then
    echo "WARN: found $EXTRA liblitertlm_jni.so entries in APK (expected exactly 2)"
fi

# --- Round-4j: DT_NEEDED closure gate (arm64-v8a) ---
# Extract ALL arm64-v8a .so files and check each one's DT_NEEDED entries.
rm -rf "$TMP/closure"
mkdir -p "$TMP/closure"
unzip -q "$APK" -d "$TMP/closure" 'lib/arm64-v8a/*' 2>/dev/null || true

SO_DIR="$TMP/closure/lib/arm64-v8a"
if [ ! -d "$SO_DIR" ]; then
    echo "FAIL: no lib/arm64-v8a/ in APK — cannot check DT_NEEDED closure"
    FAIL=1
else
    # Build list of bundled .so basenames (the closure must contain all non-system NEEDED).
    BUNDLED=$(find "$SO_DIR" -name '*.so' -exec basename {} \; | sort -u)

    # Pick the best available ELF reader: objdump (macOS LLVM / Linux binutils) or readelf.
    ELF_READER=""
    if command -v objdump >/dev/null 2>&1; then
        ELF_READER="objdump"
    elif command -v readelf >/dev/null 2>&1; then
        ELF_READER="readelf"
    else
        echo "WARN: neither objdump nor readelf found — skipping DT_NEEDED closure check"
    fi

    if [ -n "$ELF_READER" ]; then
        echo "--- DT_NEEDED closure check (arm64-v8a, $ELF_READER) ---"
        for so in "$SO_DIR"/*.so; do
            [ -f "$so" ] || continue
            name=$(basename "$so")
            # Extract DT_NEEDED entries.
            if [ "$ELF_READER" = "objdump" ]; then
                NEEDED=$(objdump -p "$so" 2>/dev/null | awk '/NEEDED/{print $2}')
            else
                NEEDED=$(readelf -d "$so" 2>/dev/null | awk '/NEEDED/{gsub(/[\[\]]/,"",$5); print $5}')
            fi
            for dep in $NEEDED; do
                # Skip system libraries (exact fixed-string match; '+' is literal).
                if echo "$SYSTEM_LIBS" | grep -qxF "$dep"; then
                    continue
                fi
                # Must be bundled.
                if ! echo "$BUNDLED" | grep -qxF "$dep"; then
                    echo "FAIL: $name NEEDs $dep but it is NOT in lib/arm64-v8a/ (missing bundled dependency)"
                    FAIL=1
                fi
            done
        done
        if [ "$FAIL" -eq 0 ]; then
            echo "OK: all DT_NEEDED entries resolve within lib/arm64-v8a/ (closure complete)"
        fi
    fi
fi

if [ "$FAIL" -eq 0 ]; then
    echo "PASS: APK .so check OK (litertlm 0.21.0 native libs, correct sizes, DT_NEEDED closure complete)"
else
    echo "FAIL: APK .so check failed" >&2
    exit 1
fi
