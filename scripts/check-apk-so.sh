#!/usr/bin/env bash
# Round-4i: verify the built debug APK contains the litertlm 0.21.0 native libs
# and NOT the stale vendored 0.8.0 or 0.13.1 ones.
#
# Expected .so sizes (from the extracted 0.21.0 AAR, jni/ dir):
#   arm64-v8a/liblitertlm_jni.so  10,005,600 bytes
#   x86_64/liblitertlm_jni.so    11,172,000 bytes
#
# Stale sizes (MUST NOT appear):
#   0.8.0:  arm64 18,658,168 / x86_64 21,829,880
#   0.13.1: arm64 14,882,984 / x86_64 18,047,168
set -euo pipefail

APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
if [ ! -f "$APK" ]; then
    echo "FAIL: APK not found at $APK" >&2
    exit 1
fi

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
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

if [ "$FAIL" -eq 0 ]; then
    echo "PASS: APK .so check OK (litertlm 0.21.0 native libs, correct sizes)"
else
    echo "FAIL: APK .so check failed" >&2
    exit 1
fi